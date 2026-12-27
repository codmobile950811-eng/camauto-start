package com.thadinana.cam;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Every NCNN native call runs on this one thread, which lives as long as the process.
 * NCNN's OpenMP runtime aborted (__kmp_abort_process) when STOP -> START called it from fresh worker threads.
 */
final class NcnnThread {
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> new Thread(r, "ncnn"));

    private NcnnThread() {}

    /** Blocks until done. An interrupt (executor shutdown) does not abandon a native call half way. */
    static <T> T call(Callable<T> job) {
        Future<T> f = EXEC.submit(job);
        boolean interrupted = false;
        try {
            while (true) {
                try { return f.get(); }
                catch (InterruptedException e) { interrupted = true; }
                catch (ExecutionException e) { throw new RuntimeException(String.valueOf(e.getCause()), e.getCause()); }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }
}
