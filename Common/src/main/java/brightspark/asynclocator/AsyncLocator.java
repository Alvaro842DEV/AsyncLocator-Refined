package brightspark.asynclocator;

import brightspark.asynclocator.logic.PendingMaps;
import brightspark.asynclocator.platform.Services;
import com.mojang.datafixers.util.Pair;
import java.text.NumberFormat;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.commands.arguments.ResourceOrTagArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;

public class AsyncLocator {
    public record Status(
            boolean executorActive,
            int activeLocates,
            int queuedLocates,
            int maxConcurrentLocates,
            int maxQueuedLocates,
            int sharedLocates) {}

    /*
     * All executor state is guarded by the AsyncLocator.class monitor so
     * that a task submission can never race a concurrent shutdown
     */
    private static ExecutorService LOCATING_EXECUTOR_SERVICE = null;
    private static ExecutorService RESULT_EXECUTOR_SERVICE = null;
    private static LocateTaskLimiter LOCATE_TASK_LIMITER = null;
    private static boolean EXECUTOR_STOPPED = false;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger(1);

    private static final ConcurrentHashMap<LocateKey, SharedLocate<?>> PENDING_LOCATES = new ConcurrentHashMap<>();

    private record LocateKey(
            MinecraftServer server, ResourceKey<Level> dimension, Object target, BlockPos pos, int searchRadius) {}

    private AsyncLocator() {}

    /**
     * Initializes the singleton executor for locating tasks using Java 21 Virtual Threads.
     *
     * Searches use virtual threads, while {@link LocateTaskLimiter} limits active and queued work independently.
     */
    public static void setupExecutorService() {
        synchronized (AsyncLocator.class) {
            shutdownExecutorService();
            EXECUTOR_STOPPED = false;
            PendingMaps.reset();

            ALConstants.logInfo("Starting locating executor service with virtual threads (Java 21+)");

            int maxConcurrent = Services.CONFIG.maxConcurrentLocates();
            int maxQueued = Services.CONFIG.maxQueuedLocates();
            LOCATE_TASK_LIMITER = new LocateTaskLimiter(maxConcurrent, maxQueued);
            ALConstants.logInfo(
                    "Locate capacity configured for {} concurrent and {} queued searches", maxConcurrent, maxQueued);

            LOCATING_EXECUTOR_SERVICE = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                    .name(ALConstants.MOD_ID + "-", THREAD_COUNTER.getAndIncrement())
                    .uncaughtExceptionHandler(
                            (t, e) -> ALConstants.logError(e, "Uncaught exception in virtual thread {}", t.getName()))
                    .factory());
            RESULT_EXECUTOR_SERVICE = Executors.newSingleThreadExecutor(Thread.ofPlatform()
                    .name(ALConstants.MOD_ID + "-results")
                    .daemon(true)
                    .uncaughtExceptionHandler(
                            (t, e) -> ALConstants.logError(e, "Uncaught exception in thread {}", t.getName()))
                    .factory());
        }
    }

    public static void shutdownExecutorService() {
        ExecutorService executor;
        List<SharedLocate<?>> pendingLocates;
        synchronized (AsyncLocator.class) {
            if (RESULT_EXECUTOR_SERVICE != null) {
                RESULT_EXECUTOR_SERVICE.shutdownNow();
                RESULT_EXECUTOR_SERVICE = null;
            }
            executor = LOCATING_EXECUTOR_SERVICE;
            LOCATING_EXECUTOR_SERVICE = null;
            LOCATE_TASK_LIMITER = null;
            EXECUTOR_STOPPED = true;
            PendingMaps.reset();
            pendingLocates = List.copyOf(PENDING_LOCATES.values());
            PENDING_LOCATES.clear();
        }

        pendingLocates.forEach(SharedLocate::shutdown);

        if (executor == null) {
            return;
        }

        ALConstants.logInfo("Shutting down locating executor service");
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                List<Runnable> pending = executor.shutdownNow();
                ALConstants.logWarn("Executor did not terminate cleanly, pending tasks: {}", pending.size());
            }
        } catch (InterruptedException ie) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public static boolean isExecutorActive() {
        synchronized (AsyncLocator.class) {
            return LOCATING_EXECUTOR_SERVICE != null && !LOCATING_EXECUTOR_SERVICE.isShutdown();
        }
    }

    public static Status status() {
        synchronized (AsyncLocator.class) {
            boolean executorActive = LOCATING_EXECUTOR_SERVICE != null && !LOCATING_EXECUTOR_SERVICE.isShutdown();
            LocateTaskLimiter.Snapshot limiter = LOCATE_TASK_LIMITER == null
                    ? new LocateTaskLimiter.Snapshot(
                            0, 0, Services.CONFIG.maxConcurrentLocates(), Services.CONFIG.maxQueuedLocates())
                    : LOCATE_TASK_LIMITER.snapshot();
            return new Status(
                    executorActive,
                    limiter.active(),
                    limiter.queued(),
                    limiter.maxConcurrent(),
                    limiter.maxQueued(),
                    PENDING_LOCATES.size());
        }
    }

    public static boolean isLevelActive(ServerLevel level) {
        MinecraftServer server = level.getServer();
        return !server.isStopped() && server.getLevel(level.dimension()) == level;
    }

    public static void updateLocateLimitsFromConfig() {
        int maxConcurrent = Services.CONFIG.maxConcurrentLocates();
        int maxQueued = Services.CONFIG.maxQueuedLocates();
        synchronized (AsyncLocator.class) {
            if (LOCATE_TASK_LIMITER != null) {
                LOCATE_TASK_LIMITER.configure(maxConcurrent, maxQueued);
                ALConstants.logInfo(
                        "Updated locate capacity to {} concurrent and {} queued searches", maxConcurrent, maxQueued);
            }
        }
    }

    private static Future<?> submitTask(
            CompletableFuture<?> completableFuture, CompletableFuture<Void> startedFuture, Runnable task) {
        synchronized (AsyncLocator.class) {
            if (LOCATING_EXECUTOR_SERVICE == null || LOCATING_EXECUTOR_SERVICE.isShutdown()) {
                if (EXECUTOR_STOPPED) {
                    ALConstants.logWarn("Locating executor service has been shut down - rejecting locate task");
                    RejectedExecutionException exception =
                            new RejectedExecutionException("Async locator executor service has been shut down");
                    startedFuture.completeExceptionally(exception);
                    completableFuture.completeExceptionally(exception);
                    return CompletableFuture.completedFuture(null);
                }
                ALConstants.logWarn("Locating executor service not initialized yet: creating lazily");
                setupExecutorService();
            }

            LocateTaskLimiter limiter = LOCATE_TASK_LIMITER;
            if (limiter == null) {
                RejectedExecutionException exception =
                        new RejectedExecutionException("Locate task limiter is not initialized");
                startedFuture.completeExceptionally(exception);
                completableFuture.completeExceptionally(exception);
                return CompletableFuture.completedFuture(null);
            }
            if (!limiter.tryAdmit()) {
                RejectedExecutionException exception =
                        new RejectedExecutionException("Async locate capacity exhausted (maximum "
                                + Services.CONFIG.maxConcurrentLocates()
                                + " concurrent and "
                                + Services.CONFIG.maxQueuedLocates()
                                + " queued searches)");
                startedFuture.completeExceptionally(exception);
                completableFuture.completeExceptionally(exception);
                return CompletableFuture.completedFuture(null);
            }

            FutureTask<Void> admittedTask = limiter.createTask(completableFuture, startedFuture, task);
            try {
                LOCATING_EXECUTOR_SERVICE.execute(admittedTask);
                return admittedTask;
            } catch (RejectedExecutionException e) {
                admittedTask.cancel(false);
                startedFuture.completeExceptionally(e);
                completableFuture.completeExceptionally(e);
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    private static void executeResultTask(Runnable task) {
        synchronized (AsyncLocator.class) {
            if (RESULT_EXECUTOR_SERVICE == null) {
                if (EXECUTOR_STOPPED) {
                    throw new RejectedExecutionException("Async locator executor service has been shut down");
                }
                ALConstants.logWarn("Locating executor service not initialized yet: creating lazily");
                setupExecutorService();
            }
            RESULT_EXECUTOR_SERVICE.execute(task);
        }
    }

    /**
     * Queues a task to locate a feature using {@link ServerLevel#findNearestMapStructure(TagKey, BlockPos, int, boolean)}
     * and returns a {@link LocateTask} with the futures for it.
     */
    public static LocateTask<BlockPos> locate(
            ServerLevel level,
            TagKey<Structure> structureTag,
            BlockPos pos,
            int searchRadius,
            boolean skipKnownStructures) {
        ALConstants.logDebug(
                "Creating locate task for {} in {} around {} within {} chunks", structureTag, level, pos, searchRadius);

        if (!skipKnownStructures) {
            return coalesced(
                    level,
                    structureTag,
                    pos,
                    searchRadius,
                    () -> startLocateLevel(level, structureTag, pos, searchRadius, false));
        }
        return startLocateLevel(level, structureTag, pos, searchRadius, true);
    }

    private static LocateTask<BlockPos> startLocateLevel(
            ServerLevel level, TagKey<Structure> structureTag, BlockPos pos, int searchRadius, boolean skipKnown) {
        CompletableFuture<BlockPos> completableFuture = new CompletableFuture<>();
        CompletableFuture<Void> startedFuture = new CompletableFuture<>();
        Future<?> future = submitTask(
                completableFuture,
                startedFuture,
                () -> doLocateLevel(completableFuture, level, structureTag, pos, searchRadius, skipKnown));
        return new LocateTask<>(level.getServer(), completableFuture, future, startedFuture);
    }

    /**
     * Queues a task to locate a feature using
     * {@link ChunkGenerator#findNearestMapStructure(ServerLevel, HolderSet, BlockPos, int, boolean)} and returns a
     * {@link LocateTask} with the futures for it.
     */
    public static LocateTask<Pair<BlockPos, Holder<Structure>>> locate(
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos pos,
            int searchRadius,
            boolean skipKnownStructures) {
        ALConstants.logDebug(
                "Creating locate task for {} in {} around {} within {} chunks", structureSet, level, pos, searchRadius);

        if (!skipKnownStructures) {
            return coalesced(
                    level,
                    structureSet,
                    pos,
                    searchRadius,
                    () -> startLocateChunkGenerator(level, structureSet, pos, searchRadius, false));
        }
        return startLocateChunkGenerator(level, structureSet, pos, searchRadius, true);
    }

    private static LocateTask<Pair<BlockPos, Holder<Structure>>> startLocateChunkGenerator(
            ServerLevel level, HolderSet<Structure> structureSet, BlockPos pos, int searchRadius, boolean skipKnown) {
        CompletableFuture<Pair<BlockPos, Holder<Structure>>> completableFuture = new CompletableFuture<>();
        CompletableFuture<Void> startedFuture = new CompletableFuture<>();
        Future<?> future = submitTask(
                completableFuture,
                startedFuture,
                () -> doLocateChunkGenerator(completableFuture, level, structureSet, pos, searchRadius, skipKnown));
        return new LocateTask<>(level.getServer(), completableFuture, future, startedFuture);
    }

    @SuppressWarnings("unchecked")
    private static <T> LocateTask<T> coalesced(
            ServerLevel level, Object target, BlockPos pos, int searchRadius, Supplier<LocateTask<T>> starter) {
        LocateKey key = new LocateKey(level.getServer(), level.dimension(), target, pos.immutable(), searchRadius);
        while (true) {
            SharedLocate<T> candidate = new SharedLocate<>(shared -> PENDING_LOCATES.remove(key, shared));
            SharedLocate<T> shared = (SharedLocate<T>) PENDING_LOCATES.putIfAbsent(key, candidate);
            boolean startsSearch = shared == null;
            if (startsSearch) shared = candidate;

            CompletableFuture<T> child;
            try {
                child = shared.subscribe(Services.CONFIG.maxConcurrentLocates() + Services.CONFIG.maxQueuedLocates());
            } catch (RejectedExecutionException exception) {
                // Rejected callers must not attach callbacks (including withTimeout) to the shared future
                CompletableFuture<T> failed = CompletableFuture.failedFuture(exception);
                return new LocateTask<>(level.getServer(), failed, failed, CompletableFuture.failedFuture(exception));
            }
            if (child == null) {
                PENDING_LOCATES.remove(key, shared);
                continue;
            }
            LocateTask<T> subscription = new LocateTask<>(level.getServer(), child, child, shared.startedFuture());

            if (!startsSearch) return subscription;

            try {
                shared.connect(starter.get());
            } catch (Throwable throwable) {
                shared.fail(throwable);
            }
            return subscription;
        }
    }

    private static void doLocateLevel(
            CompletableFuture<BlockPos> completableFuture,
            ServerLevel level,
            TagKey<Structure> structureTag,
            BlockPos pos,
            int searchRadius,
            boolean skipExistingChunks) {
        try {
            ALConstants.logDebug(
                    "Trying to locate {} in {} around {} within {} chunks", structureTag, level, pos, searchRadius);
            long start = System.nanoTime();
            BlockPos foundPos = LocateCancellation.call(
                    () -> level.findNearestMapStructure(structureTag, pos, searchRadius, skipExistingChunks));
            String time =
                    NumberFormat.getNumberInstance().format(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (foundPos == null) {
                ALConstants.logInfo("No {} found (took {}ms)", structureTag, time);
            } else {
                ALConstants.logInfo("Found {} at {} (took {}ms)", structureTag, foundPos, time);
            }
            completableFuture.complete(foundPos);
        } catch (CancellationException exception) {
            completableFuture.completeExceptionally(exception);
        } catch (Throwable t) {
            ALConstants.logError(t, "Exception while locating {} around {}", structureTag, pos);
            completableFuture.completeExceptionally(t);
        }
    }

    private static void doLocateChunkGenerator(
            CompletableFuture<Pair<BlockPos, Holder<Structure>>> completableFuture,
            ServerLevel level,
            HolderSet<Structure> structureSet,
            BlockPos pos,
            int searchRadius,
            boolean skipExistingChunks) {
        try {
            ALConstants.logDebug(
                    "Trying to locate {} in {} around {} within {} chunks", structureSet, level, pos, searchRadius);
            long start = System.nanoTime();
            Pair<BlockPos, Holder<Structure>> foundPair = LocateCancellation.call(() -> level.getChunkSource()
                    .getGenerator()
                    .findNearestMapStructure(level, structureSet, pos, searchRadius, skipExistingChunks));
            String time =
                    NumberFormat.getNumberInstance().format(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (foundPair == null) {
                ALConstants.logInfo("No {} found (took {}ms)", structureSet, time);
            } else {
                ALConstants.logInfo(
                        "Found {} at {} (took {}ms)",
                        foundPair.getSecond().value().getClass().getSimpleName(),
                        foundPair.getFirst(),
                        time);
            }
            completableFuture.complete(foundPair);
        } catch (CancellationException exception) {
            completableFuture.completeExceptionally(exception);
        } catch (Throwable t) {
            ALConstants.logError(t, "Exception while locating {} around {}", structureSet, pos);
            completableFuture.completeExceptionally(t);
        }
    }

    public static LocateTask<Pair<BlockPos, Holder<Biome>>> locateBiome(
            ServerLevel level,
            ResourceOrTagArgument.Result<Biome> biomeResult,
            BlockPos pos,
            int searchRadius,
            int horizontalStep,
            int verticalStep) {
        return locateBiome(
                level, biomeResult, biomeResult.asPrintable(), pos, searchRadius, horizontalStep, verticalStep);
    }

    public static LocateTask<Pair<BlockPos, Holder<Biome>>> locateBiome(
            ServerLevel level,
            Predicate<Holder<Biome>> biomePredicate,
            String printableName,
            BlockPos pos,
            int searchRadius,
            int horizontalStep,
            int verticalStep) {
        ALConstants.logDebug(
                "Creating locate task for biomes {} in {} around {} within {} blocks",
                printableName,
                level,
                pos,
                searchRadius);

        CompletableFuture<Pair<BlockPos, Holder<Biome>>> completableFuture = new CompletableFuture<>();
        CompletableFuture<Void> startedFuture = new CompletableFuture<>();
        Future<?> future = submitTask(
                completableFuture,
                startedFuture,
                () -> doLocateBiome(
                        completableFuture,
                        level,
                        biomePredicate,
                        printableName,
                        pos,
                        searchRadius,
                        horizontalStep,
                        verticalStep));
        return new LocateTask<>(level.getServer(), completableFuture, future, startedFuture);
    }

    private static void doLocateBiome(
            CompletableFuture<Pair<BlockPos, Holder<Biome>>> completableFuture,
            ServerLevel level,
            Predicate<Holder<Biome>> biomePredicate,
            String printableName,
            BlockPos pos,
            int searchRadius,
            int horizontalStep,
            int verticalStep) {
        try {
            ALConstants.logDebug(
                    "Trying to locate biomes {} in {} around {} within {} blocks",
                    printableName,
                    level,
                    pos,
                    searchRadius);
            long start = System.nanoTime();

            Pair<BlockPos, Holder<Biome>> foundPair = LocateCancellation.call(
                    () -> level.findClosestBiome3d(biomePredicate, pos, searchRadius, horizontalStep, verticalStep));

            String time =
                    NumberFormat.getNumberInstance().format(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (foundPair == null) {
                ALConstants.logInfo("No biome from {} found (took {}ms)", printableName, time);
            } else {
                ALConstants.logInfo(
                        "Found biome {} at {} (took {}ms)",
                        foundPair.getSecond().value().getClass().getSimpleName(),
                        foundPair.getFirst(),
                        time);
            }
            completableFuture.complete(foundPair);
        } catch (CancellationException exception) {
            completableFuture.completeExceptionally(exception);
        } catch (Throwable t) {
            ALConstants.logError(t, "Exception while locating biomes {} around {}", printableName, pos);
            completableFuture.completeExceptionally(t);
        }
    }

    /**
     * Holder of the futures for an async locate task as well as providing some helper functions.
     * The completableFuture will be completed once the call to
     * {@link ServerLevel#findNearestMapStructure(TagKey, BlockPos, int, boolean)} has completed, and will hold the
     * result of it.
     * The taskFuture is the future for the {@link Runnable} itself in the executor service.
     */
    public record LocateTask<T>(
            MinecraftServer server,
            CompletableFuture<T> completableFuture,
            Future<?> taskFuture,
            CompletableFuture<Void> startedFuture) {

        public LocateTask(MinecraftServer server, CompletableFuture<T> completableFuture, Future<?> taskFuture) {
            this(server, completableFuture, taskFuture, CompletableFuture.completedFuture(null));
        }

        /**
         * Helper function that calls {@link CompletableFuture#thenAccept(Consumer)} with the given action.
         * Bear in mind that the action will be executed from the task's thread. If you intend to change any game data,
         * it's strongly advised you use {@link #thenOnServerThread(Consumer)} instead so that it's queued and executed
         * on the main server thread instead.
         * Note: Will NOT be called if an exception occurred: use {@link #onError} for that.
         */
        public LocateTask<T> then(Consumer<T> action) {
            completableFuture.thenAccept(action);
            return this;
        }

        /**
         * Helper function that calls {@link CompletableFuture#thenAccept(Consumer)} with the given action on the server
         * thread.
         * Note: Will NOT be called if an exception occurred: use {@link #onErrorOnServerThread} for that.
         */
        public LocateTask<T> thenOnServerThread(Consumer<T> action) {
            completableFuture.thenAccept(result -> deferToServerThread(() -> action.accept(result)));
            return this;
        }

        /**
         * Returns a task whose result is function applied to this task's result on Async Locator's result
         * thread, never on the server thread, even if this task has already finished. Use it for expensive work on
         * the result that only reads thread-safe data.
         */
        public <R> LocateTask<R> thenApplyOffThread(Function<T, R> function) {
            return new LocateTask<>(
                    server,
                    completableFuture.thenApplyAsync(function, AsyncLocator::executeResultTask),
                    taskFuture,
                    startedFuture);
        }

        /**
         * Executes errorHandler when task fails with an exception (on task's thread).
         */
        public LocateTask<T> onError(Consumer<Throwable> errorHandler) {
            completableFuture.exceptionally(t -> {
                errorHandler.accept(t);
                return null;
            });
            return this;
        }

        /**
         * Executes errorHandler when task fails with an exception (on server thread)
         */
        public LocateTask<T> onErrorOnServerThread(Consumer<Throwable> errorHandler) {
            completableFuture.exceptionally(t -> {
                deferToServerThread(() -> errorHandler.accept(t));
                return null;
            });
            return this;
        }

        /**
         * Handles both success and error cases (on task's thread).
         * @param handler receives (result, throwable) one will always be null
         */
        public LocateTask<T> handle(BiConsumer<T, Throwable> handler) {
            completableFuture.handle((result, throwable) -> {
                handler.accept(result, throwable);
                return null;
            });
            return this;
        }

        /**
         * Handles both success and error cases (on server thread)
         * @param handler receives (result, throwable) one will always be null
         */
        public LocateTask<T> handleOnServerThread(BiConsumer<T, Throwable> handler) {
            completableFuture.handle((result, throwable) -> {
                deferToServerThread(() -> handler.accept(result, throwable));
                return null;
            });
            return this;
        }

        /*
         * Always queues the runnable onto the server thread instead of running it immediately.
         * This avoids callbacks firing before the caller has finished its setup
         */
        private void deferToServerThread(Runnable runnable) {
            server.schedule(new TickTask(server.getTickCount(), runnable));
        }

        /*
         * Fails this task with a {@link TimeoutException} if it does not finish within the given time
         * after acquiring execution capacity. Time spent waiting in the queue is not counted.
         */
        public LocateTask<T> withTimeout(long timeout, TimeUnit unit) {
            startedFuture.thenRun(() -> completableFuture.orTimeout(timeout, unit));
            completableFuture.whenComplete((result, throwable) -> {
                if (throwable instanceof TimeoutException) taskFuture.cancel(true);
            });
            return this;
        }

        /*
         * Cancels this caller's futures so pending callbacks are not run.
         * Cancellation is cooperative: vanilla searches stop at the next checkpoint, not during
         * an ongoing storage read, generation operation, or structure reference update.
         */
        public void cancel() {
            taskFuture.cancel(true);
            completableFuture.cancel(false);
        }
    }
}
