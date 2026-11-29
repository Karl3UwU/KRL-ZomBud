package io.github.karl3uwu.zombud.core;

/** Where the signature code in core logs: the agent passes its Logger, the launcher its log file, tests nothing. */
public interface SigLog {
    void info(String message);

    void warn(String message);

    SigLog NONE = new SigLog() {
        @Override
        public void info(String message) {}

        @Override
        public void warn(String message) {}
    };
}
