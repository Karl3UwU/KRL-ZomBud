package io.github.karl3uwu.zombud;
import io.github.karl3uwu.zombud.api.LuaJSON;

import java.io.PrintStream;
import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public class Logger {
    private static final String TAG               = "[KRL]";
    private static final int MAX_ARG_LEN          = 128;
    private static final int DEFAULT_MAX_LINE_LEN = 400;

    private enum Channel { OUT, ERR }
    private static final Channel STDOUT = Channel.OUT;
    private static final Channel STDERR = Channel.ERR;

    // save before PZ overrides them, so we can still log to console even if PZ's logger is messed up
    private static final PrintStream _out = System.out;
    private static final PrintStream _err = System.err;

    public static final int TRACE2 = 3;
    public static final int TRACE =  2;
    public static final int DEBUG =  1;
    public static final int INFO  =  0;
    public static final int WARN  = -1;
    public static final int ERROR = -2;
    public static final int DEFAULT_LEVEL = INFO;

    public static final Instance DEFAULT = new Instance(DEFAULT_LEVEL, DEFAULT_MAX_LINE_LEN);

    /**
     * The level from {@code KRL_VERBOSITY}, or null when it is unset or invalid. The single place that reads the
     * variable: parsed once, when this class initializes (which also applies it, so it covers logging before
     * premain reads its arguments); {@link Agent#premain} then uses it to override the {@code verbosity} argument.
     */
    private static final Integer ENV_LEVEL;

    // should be after DEFAULT declaration bc static fields and static {} blocks execute strictly in source order.
    static {
        ENV_LEVEL = parseEnvVerbosity(envVerbosity());
        if (ENV_LEVEL != null) {
            Logger.setLevel(ENV_LEVEL);
            Logger.info("set Logger verbosity to " + ENV_LEVEL + " from " + ModIdentity.ENV_VERBOSITY + " environment variable");
        }
    }

    /** Value of {@code KRL_VERBOSITY}; warns if only ZombieBuddy's {@code ZB_VERBOSITY} is set. */
    static String envVerbosity() {
        String value = System.getenv(ModIdentity.ENV_VERBOSITY);
        if (Utils.isBlank(value) && !Utils.isBlank(System.getenv(ModIdentity.LEGACY_ENV_VERBOSITY))) {
            Logger.warn(ModIdentity.LEGACY_ENV_VERBOSITY + " is set but no longer read; use " + ModIdentity.ENV_VERBOSITY);
        }
        return value;
    }

    private static Integer parseEnvVerbosity(String value) {
        if (Utils.isBlank(value)) return null;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            Logger.error("invalid " + ModIdentity.ENV_VERBOSITY + " value: " + value);
            return null;
        }
    }

    /** The level set by {@code KRL_VERBOSITY}, or null when it is unset or invalid (see {@link #ENV_LEVEL}). */
    static Integer envLevel() {
        return ENV_LEVEL;
    }

    public static class Instance {
        private final String[] m_tags;
        private final String m_tagStr; // preformatted tag string for efficiency
        private final Set<String> m_dedup = ConcurrentHashMap.newKeySet(); // for once logging
        private final int m_maxLineLen;

        // mutable
        private int m_level;

        Instance(int level, int maxLineLen, String... tags) {
            m_level      = level;
            m_maxLineLen = maxLineLen;
            m_tags       = tags;
            m_tagStr     = tags.length == 0 ? "" : Arrays.stream(tags).map(t -> "[" + t + "]").collect(Collectors.joining(" ", "", " "));
        }

        public void setLevel(int level)  { this.m_level = level; }

        public Instance withTag(String tag) { return withTag(tag, m_level); }

        public Instance withTag(String tag, int level) {
            if (Utils.isBlank(tag)) return this;

            String[] newTags = Arrays.copyOf(m_tags, m_tags.length + 1);
            newTags[m_tags.length] = tag;
            return new Instance(m_level, m_maxLineLen, newTags);
        }

        public boolean log(int level, String message, boolean bOnce, Object... args) {
            if (m_level < level) return false;

            if (message.length() > m_maxLineLen) {
                message = message.substring(0, m_maxLineLen - 3) + "...";
            } else if (args != null && args.length > 0) {
                message += " " + formatArgs(args, 0, m_maxLineLen - message.length() - 1);
            }

            if (bOnce && !m_dedup.add(message)) return false;

            String lp = switch (level) {
                case TRACE -> "[t]";
                case DEBUG -> "[d]";
                case WARN  -> "[?]";
                case ERROR -> "[!]";
                default    -> "";
            };
            msg(level <= WARN ? STDERR : STDOUT, lp, m_tagStr + message);
            return true;
        }

        public void printStackTrace(Throwable t) {
            Logger.printStackTrace(t);
        }

        public class Once {
            public boolean trace(String message, Object... args) {  return log(TRACE, message, true, args); }
            public boolean debug(String message, Object... args) {  return log(DEBUG, message, true, args); }
            public boolean info( String message, Object... args) {  return log(INFO,  message, true, args); }
            public boolean warn( String message, Object... args) {  return log(WARN,  message, true, args); }
            public boolean error(String message, Object... args) {  return log(ERROR, message, true, args); }
        }

        public final Once once = new Once();

        public void trace(String message, Object... args) { log(TRACE, message, false, args); }
        public void debug(String message, Object... args) { log(DEBUG, message, false, args); }
        public void info( String message, Object... args) { log(INFO,  message, false, args); }
        public void warn( String message, Object... args) { log(WARN,  message, false, args); }
        public void error(String message, Object... args) { log(ERROR, message, false, args); }
    }

    private static String add_prefix(String prefix, String msg) {
        if (msg == null)    return prefix != null ? prefix : "";
        if (Utils.isBlank(prefix)) return msg;
        boolean needSpace = prefix.endsWith("]") && !msg.startsWith("[") && !msg.startsWith(" ");
        return needSpace ? prefix + " " + msg : prefix + msg;
    }

    private static void msg(Channel ch, String msg) { msg(ch, null, msg); }
    private static void msg(Channel ch, String prefix, String msg) {
        final PrintStream priStream = (ch == STDOUT) ? System.out : System.err;
        final PrintStream secStream = (ch == STDOUT) ? _out : _err;

        msg = add_prefix(TAG, msg);
        msg = add_prefix(prefix, msg);
        try {
            priStream.println(msg);
        } catch (Throwable t) { // might fail on game boot
            secStream.println(msg);
        }
    }

    private static final Map<String, Instance> _instances = new ConcurrentHashMap<>();
    public static Instance get(String tag) { return get(tag, DEFAULT_LEVEL); }
    public static Instance get(String tag, int level) {
        if (tag == null) return DEFAULT;
        return _instances.computeIfAbsent(tag, t -> new Instance(level, DEFAULT.m_maxLineLen, t));
    }

    public static final Instance.Once once = DEFAULT.once;

    public static void log(int lv, String m, Object... args) { DEFAULT.log(lv, m, false, args); }
    public static void trace(String message, Object... args) { DEFAULT.trace(message, args); }
    public static void debug(String message, Object... args) { DEFAULT.debug(message, args); }
    public static void info( String message, Object... args) { DEFAULT.info( message, args); }
    public static void warn( String message, Object... args) { DEFAULT.warn( message, args); }
    public static void error(String message, Object... args) { DEFAULT.error(message, args); }

    // intentionally package-private; mods shouldl use Instance's public setLevel
    static void setLevel(int level) { DEFAULT.setLevel(level); }
    public static int getLevel() { return DEFAULT.m_level; }

    public static void printStackTrace(Throwable t) {
        printStackTrace(t, -1);
    }

    public static void printStackTrace(Throwable t, int maxFrames) {
        boolean bFilter = Agent.arguments().containsKey("filter_stacktrace"); // undocumented; intentionally omitted from CommandLine.md
        if (!bFilter && maxFrames < 0) {
            t.printStackTrace();
            return;
        }

        while (t != null) {
            msg(STDERR, t.toString());
            int frameCount = 0;
            for (StackTraceElement f : t.getStackTrace()) {
                if (!bFilter || f.getClassName().startsWith("io.github.karl3uwu.zombud"))
                    msg(STDERR, "    at " + f);
                if (maxFrames > 0 && ++frameCount >= maxFrames)
                    break;
            }
            t = t.getCause();
            if (t != null) msg(STDERR, "  Caused by:");
        }
    }

    public static String formatArray(Object arr) {
        int len = Array.getLength(arr);

        return IntStream.range(0, len)
            .mapToObj(i -> formatArg(Array.get(arr, i)))
            .collect(Collectors.joining(", ", "[", "]"));
    }

    public static String formatList(List<?> list) {
        return list.stream()
            .map(Logger::formatArg)
            .collect(Collectors.joining(", ", "[", "]"));
    }

    private static final Map<String, String> REPLACE_PREFIXES = Map.of(
        "@io.github.karl3uwu.zombud.annotations.", "@"
    );

    /** Format an object for logging: strings quoted, arrays expanded, length capped. */
    private static final LuaJSON _luaJSON = new LuaJSON(5, MAX_ARG_LEN, LuaJSON.Flags.STRIP_QUOTES, LuaJSON.Flags.ADD_SPACE_AFTER_COMMA);
    public static String formatArg(Object o) {
        if (o == null) return "null";

        for (var entry : _formatters.entrySet()) {
            if (entry.getKey().isInstance(o)) {
                try {
                    return entry.getValue().apply(o);
                } catch (Throwable t) {
                    Logger.error("Formatter for " + entry.getKey() + " threw an exception on object: " + o, t);
                    // fallback to default formatting
                    break;
                }
            }
        }

        if (o.getClass().isArray())  return formatArray(o);
        if (o instanceof List<?> l)  return formatList(l);
        if (o.getClass().isRecord()) return o.toString(); // records have a nice toString by default
        if (LuaJSON.canSerialize(o)) return _luaJSON.toJson(o);

        String s = o.toString();

        for (var entry : REPLACE_PREFIXES.entrySet()) {
            if (s.startsWith(entry.getKey())) {
                s = s.replace(entry.getKey(), entry.getValue());
                break;
            }
        }

        if (s.length() > MAX_ARG_LEN && (!(o instanceof Throwable)))
            s = s.substring(0, MAX_ARG_LEN - 3) + "...";
        if (o instanceof String) return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        return s;
    }

    public static String formatArgs(Object[] args)        { return formatArgs(args, 0, DEFAULT_MAX_LINE_LEN); }
    public static String formatArgs(Object[] args, int f) { return formatArgs(args, f, DEFAULT_MAX_LINE_LEN); }

    public static String formatArgs(Object[] args, int fromIndex, int maxLineLen) {
        if (args == null || fromIndex >= args.length || maxLineLen <= 0) return "";

        StringBuilder sb = new StringBuilder();
        for (int i = fromIndex; i < args.length; i++) {
            if (i > fromIndex) sb.append(" ");
            sb.append(formatArg(args[i]));
            if (sb.length() > maxLineLen) {
                sb.setLength(maxLineLen - 3);
                sb.append("...");
                break;
            }
        }
        return sb.toString();
    }

    private static final Map<Class<?>, Function<Object, String>> _formatters = new ConcurrentHashMap<>();
    public static void addFormatter(Class<?> cls, Function<Object, String> formatter) {
        _formatters.put(cls, formatter);
    }
}
