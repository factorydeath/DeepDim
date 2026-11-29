package com.deepdim;

import android.content.Context;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Одна постоянная root-сессия (как в libsu): процесс {@code su} запускается
 * один раз, команды пишутся в его stdin, конец вывода отмечается маркером
 * с кодом возврата. Сдвиг слайдера больше не порождает новые процессы su.
 *
 * <p>Все вызовы — только из фоновых потоков: первый запрос может ждать ответа
 * менеджера root (Magisk/KernelSU) до {@link #FIRST_REQUEST_TIMEOUT_MS}.
 */
public final class RootShell {

    public static final class Result {
        public final int code;
        public final String out;

        Result(int code, String out) {
            this.code = code;
            this.out = out == null ? "" : out;
        }

        public boolean ok() {
            return code == 0;
        }
    }

    /** Код «нет root / сессия не запустилась». */
    public static final int CODE_NO_ROOT = 127;
    /** Код таймаута: сессия убита, следующая команда откроет новую. */
    public static final int CODE_TIMEOUT = 124;

    private static final int FIRST_REQUEST_TIMEOUT_MS = 20000;
    private static final String MARKER = "__DEEPDIM_END_";
    private static final String EOF = "\u0000EOF";
    private static final String[] CANDIDATES = {"su", "/system/bin/su", "/system/xbin/su", "/sbin/su"};

    private static final Object LOCK = new Object();
    private static volatile Boolean sAvailable;

    // Состояние сессии; доступ только под LOCK.
    private static Process sProcess;
    private static Writer sInput;
    private static BlockingQueue<String> sLines;
    private static long sCounter;

    private RootShell() {
    }

    /**
     * Root действительно доступен (uid=0). Результат кэшируется в памяти до
     * {@link #resetCache()}. Блокирует поток: при первом вызове может показать
     * запрос менеджера root.
     */
    public static boolean isAvailable() {
        Boolean known = sAvailable;
        if (known != null) return known;
        synchronized (LOCK) {
            known = sAvailable;
            if (known != null) return known;
            Result r = runLocked("id", FIRST_REQUEST_TIMEOUT_MS);
            boolean ok = r.ok() && r.out.contains("uid=0");
            if (!ok) closeLocked();
            sAvailable = ok;
            return ok;
        }
    }

    /**
     * Root можно использовать без новых запросов пользователю: пользователь
     * сам проверил root кнопкой (результат сохранён в {@link Prefs#rootState()})
     * и su всё ещё отвечает. Это значение читается в момент применения, а не
     * кэшируется движком.
     */
    public static boolean usable(Context context) {
        if (Prefs.get(context).rootState() != Prefs.ROOT_YES) return false;
        return isAvailable();
    }

    /** Последний известный результат без обращения к su (можно звать с главного потока). */
    public static Boolean cached() {
        return sAvailable;
    }

    /** Забывает результат проверки и закрывает сессию (например, после выдачи root). */
    public static void resetCache() {
        synchronized (LOCK) {
            sAvailable = null;
            closeLocked();
        }
    }

    public static Result run(String command) {
        return run(command, 15000);
    }

    public static Result run(String command, int timeoutMs) {
        synchronized (LOCK) {
            if (Boolean.FALSE.equals(sAvailable)) {
                return new Result(CODE_NO_ROOT, "su: not available");
            }
            return runLocked(command, timeoutMs);
        }
    }

    // ------------------------------------------------------------- internals

    private static Result runLocked(String command, int timeoutMs) {
        if (!ensureSessionLocked()) {
            return new Result(CODE_NO_ROOT, "su: cannot start");
        }
        String marker = MARKER + (++sCounter) + "_";
        try {
            // Команда в группе: stdin закрыт, stderr слит в stdout. Затем маркер с кодом.
            sInput.write("{\n" + command + "\n} </dev/null 2>&1\necho \"" + marker + "$?\"\n");
            sInput.flush();
        } catch (IOException e) {
            closeLocked();
            return new Result(CODE_NO_ROOT, e.toString());
        }

        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
        while (true) {
            long left = deadline - System.currentTimeMillis();
            String line;
            try {
                line = left > 0 ? sLines.poll(left, TimeUnit.MILLISECONDS) : null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                line = null;
            }
            if (line == null) {
                // Таймаут: состояние сессии неизвестно, убиваем её целиком.
                closeLocked();
                return new Result(CODE_TIMEOUT, sb.toString().trim());
            }
            if (EOF.equals(line)) {
                closeLocked();
                return new Result(CODE_NO_ROOT, sb.toString().trim());
            }
            int at = line.indexOf(marker);
            if (at >= 0) {
                if (at > 0) sb.append(line, 0, at).append('\n');
                int code;
                try {
                    code = Integer.parseInt(line.substring(at + marker.length()).trim());
                } catch (NumberFormatException e) {
                    code = 125;
                }
                return new Result(code, sb.toString().trim());
            }
            sb.append(line).append('\n');
        }
    }

    private static boolean ensureSessionLocked() {
        if (sProcess != null && sProcess.isAlive() && sInput != null) return true;
        closeLocked();
        Process process = null;
        for (String candidate : CANDIDATES) {
            try {
                process = new ProcessBuilder(candidate).redirectErrorStream(true).start();
                break;
            } catch (IOException ignored) {
                // Бинарника нет по этому пути — пробуем следующий. Таймаут запроса
                // root сюда не относится: он обрабатывается в runLocked.
            }
        }
        if (process == null) return false;

        final Process p = process;
        final BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) queue.add(line);
            } catch (IOException ignored) {
            }
            queue.add(EOF);
        }, "deepdim-su-reader");
        reader.setDaemon(true);
        reader.start();

        sProcess = p;
        sInput = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
        sLines = queue;
        return true;
    }

    private static void closeLocked() {
        Process p = sProcess;
        sProcess = null;
        if (sInput != null) {
            try {
                sInput.write("exit\n");
                sInput.flush();
            } catch (IOException ignored) {
            }
            try {
                sInput.close();
            } catch (IOException ignored) {
            }
        }
        sInput = null;
        sLines = null;
        if (p != null) p.destroy();
    }
}
