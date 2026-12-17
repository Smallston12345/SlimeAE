package me.ddggdd135.slimeae.utils;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.slimeae.SlimeAEPlugin;

/**
 * 自動合成的診斷輸出。
 *
 * <p>獨立寫到 {@code plugins/SlimeAEPlugin/logs/autocraft-0.log}, 不轉發到伺服器主控台,
 * 所以不會洗版, 也不用開 debug 就能一直收集。滿 2MB 自動輪替, 最多保留 3 份。
 *
 * <p>第一次使用時才建立檔案; 建立失敗就永久停用(只警告一次), 不會拖累呼叫端。
 */
public final class AutoCraftLog {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_FILES = 3;

    private static volatile Logger logger;
    private static volatile boolean unavailable;

    private AutoCraftLog() {}

    public static void write(@Nonnull String message) {
        write(message, null);
    }

    public static void write(@Nonnull String message, @Nullable Throwable throwable) {
        Logger log = get();
        if (log == null) return;
        if (throwable == null) log.info(message);
        else log.log(Level.WARNING, message, throwable);
    }

    /** 日誌檔的位置, 只拿來在主控台提示「去哪裡看」。 */
    @Nonnull
    public static String path() {
        try {
            File dir = new File(SlimeAEPlugin.getInstance().getDataFolder(), "logs");
            return new File(dir, "autocraft-0.log").getPath();
        } catch (Exception e) {
            return "plugins/SlimeAEPlugin/logs/autocraft-0.log";
        }
    }

    @Nullable private static Logger get() {
        Logger local = logger;
        if (local != null) return local;
        if (unavailable) return null;

        synchronized (AutoCraftLog.class) {
            if (logger != null) return logger;
            if (unavailable) return null;

            try {
                File dir = new File(SlimeAEPlugin.getInstance().getDataFolder(), "logs");
                if (!dir.isDirectory() && !dir.mkdirs()) {
                    throw new IOException("無法建立目錄: " + dir.getAbsolutePath());
                }

                Logger created = Logger.getLogger("SlimeAE-AutoCraft");
                created.setUseParentHandlers(false); // 關鍵: 不要轉發到伺服器主控台
                created.setLevel(Level.ALL);

                // LogManager 是 JVM 層級的, 外掛重載後可能拿到同一個 Logger。
                // 先把舊 handler 收掉, 否則每次重載都會多疊一份, 一行寫成好幾行。
                for (Handler old : created.getHandlers()) {
                    created.removeHandler(old);
                    try {
                        old.close();
                    } catch (Exception ignored) {
                        // 關不掉就算了, 反正已經移除
                    }
                }

                FileHandler handler = new FileHandler(
                        new File(dir, "autocraft-%g.log").getAbsolutePath(), MAX_BYTES, MAX_FILES, true);
                handler.setFormatter(new CompactFormatter());
                handler.setLevel(Level.ALL);
                created.addHandler(handler);

                logger = created;
                return created;
            } catch (Exception e) {
                unavailable = true; // 只試一次, 免得每次呼叫都重試失敗
                SlimeAEPlugin.getInstance()
                        .getLogger()
                        .log(Level.WARNING, "無法建立自動合成日誌檔, 診斷輸出已停用", e);
                return null;
            }
        }
    }

    /** 一筆一行: {@code [2026-09-14 09:57:41] 訊息}, 有例外就把堆疊接在後面。 */
    private static final class CompactFormatter extends Formatter {
        private static final DateTimeFormatter TS =
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

        @Override
        public String format(LogRecord record) {
            StringBuilder sb = new StringBuilder(128);
            sb.append('[')
                    .append(TS.format(Instant.ofEpochMilli(record.getMillis())))
                    .append("] ")
                    .append(formatMessage(record))
                    .append(System.lineSeparator());

            Throwable thrown = record.getThrown();
            if (thrown != null) {
                StringWriter sw = new StringWriter();
                try (PrintWriter pw = new PrintWriter(sw)) {
                    thrown.printStackTrace(pw);
                }
                sb.append(sw);
            }
            return sb.toString();
        }
    }
}
