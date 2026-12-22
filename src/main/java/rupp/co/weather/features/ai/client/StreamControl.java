package rupp.co.weather.features.ai.client;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

public final class StreamControl {
    private final AtomicReference<Stream<String>> body = new AtomicReference<>();
    private final AtomicReference<Thread> worker = new AtomicReference<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public void start() {
        worker.set(Thread.currentThread());
        check();
    }

    public void attach(Stream<String> lines) {
        body.set(lines);
        check();
    }

    public void check() {
        if (cancelled.get()) throw new CancellationException();
    }

    public void detach() {
        body.set(null);
        worker.set(null);
    }

    public void cancel() {
        if (!cancelled.compareAndSet(false, true)) return;
        Thread task = worker.getAndSet(null);
        if (task != null && task != Thread.currentThread()) task.interrupt();
        Stream<String> lines = body.getAndSet(null);
        if (lines != null) lines.close();
    }
}
