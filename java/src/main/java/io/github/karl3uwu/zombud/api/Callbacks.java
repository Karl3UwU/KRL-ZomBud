package io.github.karl3uwu.zombud.api;
import io.github.karl3uwu.zombud.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

// not 'Events' to not mix stuff with PZ API
public final class Callbacks {
    public static final Callback onGameInitComplete = new Callback("onGameInitComplete", CBType.ONCE);
    public static final Callback onDisplayCreate    = new Callback("onDisplayCreate",    CBType.MANY);
    public static final Callback afterExposeAll     = new Callback("afterExposeAll",     CBType.MANY);
    public static final Callback onEndFrameUI       = new Callback("onEndFrameUI",       CBType.FREQUENT);
    public static final Callback beforeLuaInit      = new Callback("beforeLuaInit",      CBType.MANY);
    public static final Callback afterLuaInit       = new Callback("afterLuaInit",       CBType.MANY);

    private Callbacks() {}

    enum CBType {
        ONCE,
        MANY,
        FREQUENT // for callbacks that can be fired multiple times per frame (e.g. onRender)
    }

    /**
     * A named hook with any number of listeners. A {@code ONCE} callback runs its listeners at most once, even when
     * {@link #run} is called again or from several threads; {@code MANY} and {@code FREQUENT} callbacks run them on
     * every {@link #run}.
     */
    public static final class Callback {
        private final String name;
        private final CBType type;
        private final List<Runnable> callbacks = new CopyOnWriteArrayList<>();
        private final AtomicBoolean fired = new AtomicBoolean(false);
        private final AtomicInteger errCount = new AtomicInteger();

        private Callback(String name, CBType type) {
            this.name = name;
            this.type = type;
        }

        public void register(Runnable callback) {
            if (callback != null) {
                callbacks.add(callback);
            }
        }

        public void run() {
            if (fired.getAndSet(true) && type == CBType.ONCE) return;

            if (type != CBType.FREQUENT) {
                Logger.info("Running " + callbacks.size() + " callbacks for " + name);
            }

            for (Runnable callback : callbacks) {
                try {
                    callback.run();
                } catch (Throwable t) {
                    int errors = errCount.incrementAndGet();
                    if (errors < 50) {
                        Logger.printStackTrace(t);
                    } else if (errors == 50) {
                        Logger.error("Too many errors in " + name + " callbacks; suppressing further error logs.");
                    }
                }
            }
        }
    }
}

