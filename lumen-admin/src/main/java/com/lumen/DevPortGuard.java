package com.lumen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 启动前端口自愈。
 *
 * <p>上一次调试进程没退干净（点了停止但其实还活着、或者命令行起的实例忘了关）时，
 * 再点启动就会直接抛 "Web server failed to start. Port 6039 was already in use."，
 * 前面七八十秒的初始化全部白跑。这里在 Spring 容器拉起之前把占着该端口的残留
 * Java 进程结束掉，IDEA / 命令行 / 打包运行三种方式都不会再因端口冲突失败。</p>
 *
 * <p>只处理「监听该端口且进程名是 java」的情况：端口被 MySQL、nginx 之类占用时
 * 只打一条日志提示，不擅自结束别人的进程。环境变量 LUMEN_PORT_GUARD=off 可完全关闭。</p>
 */
public final class DevPortGuard {

    private static final Logger log = LoggerFactory.getLogger(DevPortGuard.class);
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");
    /** 默认后端端口，与 application.yml 的 server.port 保持一致 */
    private static final int DEFAULT_PORT = 6039;

    private DevPortGuard() {
    }

    /** 从启动参数里取 --server.port=xxxx，取不到就用默认端口 */
    public static int resolvePort(String[] args) {
        if (args != null) {
            for (String arg : args) {
                if (arg != null && arg.startsWith("--server.port=")) {
                    try {
                        return Integer.parseInt(arg.substring("--server.port=".length()).trim());
                    } catch (NumberFormatException ignored) {
                        // 参数不是数字就用默认端口
                    }
                }
            }
        }
        return DEFAULT_PORT;
    }

    /** 端口被上一个残留的 Java 进程占着就结束它，等到端口真正释放再返回 */
    public static void freeIfOccupied(int port) {
        if ("off".equalsIgnoreCase(System.getenv("LUMEN_PORT_GUARD"))) {
            return;
        }
        List<Long> pids = listeningPids(port);
        if (pids.isEmpty()) {
            return;
        }
        long self = ProcessHandle.current().pid();
        for (Long pid : pids) {
            if (pid == null || pid <= 0 || pid == self) {
                continue;
            }
            if (!isJavaProcess(pid)) {
                log.warn("端口 {} 被非 Java 进程占用（PID {}），不自动处理，请手动确认", port, pid);
                continue;
            }
            log.warn("端口 {} 被上一次未退出的 Java 进程占用（PID {}），已结束它，继续启动", port, pid);
            destroy(pid);
        }
        // 进程收到强制结束后端口释放不是瞬间的，最多等 10 秒
        for (int i = 0; i < 50 && !listeningPids(port).isEmpty(); i++) {
            sleep(200L);
        }
        if (!listeningPids(port).isEmpty()) {
            log.warn("端口 {} 仍被占用，启动可能失败，请用 netstat -ano | findstr :{} 排查", port, port);
        }
    }

    /** 查监听指定端口的进程号，查不到返回空列表 */
    private static List<Long> listeningPids(int port) {
        List<Long> pids = new ArrayList<>();
        String output = WINDOWS
                ? exec("netstat", "-ano", "-p", "TCP")
                : exec("bash", "-c", "lsof -nP -iTCP:" + port + " -sTCP:LISTEN -t 2>/dev/null || true");
        if (output.isBlank()) {
            return pids;
        }
        if (WINDOWS) {
            Matcher matcher = Pattern.compile(":" + port + "\\s+\\S+\\s+LISTENING\\s+(\\d+)").matcher(output);
            while (matcher.find()) {
                pids.add(Long.parseLong(matcher.group(1)));
            }
        } else {
            for (String line : output.split("\\R")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && trimmed.chars().allMatch(Character::isDigit)) {
                    pids.add(Long.parseLong(trimmed));
                }
            }
        }
        return pids;
    }

    /** 判断进程是不是 Java，避免误伤同端口的其他服务 */
    private static boolean isJavaProcess(long pid) {
        if (WINDOWS) {
            String output = exec("tasklist", "/FI", "PID eq " + pid, "/FO", "CSV", "/NH");
            return output.toLowerCase().contains("java");
        }
        return ProcessHandle.of(pid)
                .flatMap(handle -> handle.info().command())
                .map(command -> command.toLowerCase().contains("java"))
                .orElse(false);
    }

    /** 先走 ProcessHandle 强制结束，Windows 上再用 taskkill 兜底 */
    private static void destroy(long pid) {
        ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        if (WINDOWS) {
            exec("taskkill", "/F", "/PID", String.valueOf(pid));
        }
    }

    /** 跑一条命令并取全部输出，超时或异常都返回空串，绝不因为清理端口把启动搞挂 */
    private static String exec(String... command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            StringBuilder builder = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    builder.append(line).append('\n');
                }
            }
            process.waitFor(5, TimeUnit.SECONDS);
            return builder.toString();
        } catch (Exception e) {
            return "";
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
