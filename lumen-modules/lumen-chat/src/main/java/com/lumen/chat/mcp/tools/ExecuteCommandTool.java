package com.lumen.chat.mcp.tools;

import dev.langchain4j.agent.tool.Tool;
import com.lumen.chat.mcp.service.core.BuiltinToolProvider;
import com.lumen.chat.service.coding.CodingEventChannel;
import com.lumen.chat.service.coding.CodingSseEvent;
import com.lumen.chat.utils.ChildProcessSecretSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 命令执行工具（编程能力用）。
 *
 * <p>在会话工作目录内执行白名单命令，返回 stdout+stderr 尾部（8KB）。</p>
 *
 * <p><b>安全边界（原实现只有"首个词在不在白名单"，参数完全放行，等于本机任意代码执行；
 * 现在按"命令 + 子命令 + 参数"三层收敛）：</b></p>
 * <ol>
 *   <li><b>命令白名单</b>：首段必须是允许的构建/工具链命令；</li>
 *   <li><b>子命令黑名单</b>：禁止把仓库推走或发布（git push、npm publish、pip upload 等）；</li>
 *   <li><b>参数级校验</b>：
 *     <ul>
 *       <li>拒绝解释器的"一行代码"开关（python -c/-m、node -e/--eval/-p），
 *           这是绕过一切白名单的最短路径；</li>
 *       <li>拒绝危险字符（shell 元字符 + Windows 命令解释器的 % ! ^ 展开符）；</li>
 *       <li>参数里的绝对路径、含 .. 的相对路径都必须落在会话工作目录内；</li>
 *     </ul>
 *   </li>
 *   <li><b>进程治理</b>：超时杀整棵进程树（npm/mvn 会派生 node/javac 孙进程）；</li>
 *   <li><b>输出治理</b>：回给模型的输出做密钥脱敏、按字符边界解码，避免把密钥带进模型上下文。</li>
 * </ol>
 *
 */
@Component
public class ExecuteCommandTool implements BuiltinToolProvider {

    private static final Logger log = LoggerFactory.getLogger(ExecuteCommandTool.class);

    public static final String DESCRIPTION = "Executes a shell command in the workspace directory. " +
        "Command must be in the allowed whitelist (npm/pnpm/yarn/git/mvn/gradle/java/javac/" +
        "python/pip/node/tsc/eslint/prettier/cat/ls/dir/echo). " +
        "Interpreter one-liners (python -c, node -e) and absolute paths outside the workspace are rejected. " +
        "Returns combined stdout+stderr tail (8KB). 30s timeout.";

    /** 允许的命令白名单（首段） */
    private static final Set<String> ALLOWED_COMMANDS = Set.of(
        "npm", "pnpm", "yarn", "git", "mvn", "gradle", "java", "javac",
        "python", "python3", "pip", "node", "tsc", "eslint", "prettier",
        "cat", "ls", "dir", "echo"
    );

    /** 禁止的 shell / 命令解释器元字符（Windows .cmd 会做 %VAR% 与 ^ 转义展开） */
    private static final String FORBIDDEN_CHARS = "&|;`$<>\n\r%^!\u0000";

    /** 解释器的"直接执行代码"开关：这些开关让白名单形同虚设，一律拒绝 */
    private static final Map<String, Set<String>> FORBIDDEN_FLAGS = Map.of(
        "python", Set.of("-c", "--command", "-m"),
        "python3", Set.of("-c", "--command", "-m"),
        "node", Set.of("-e", "--eval", "-p", "--print", "--eval-require"),
        "java", Set.of("-jar"),
        "mvn", Set.of("-f", "--file")
    );

    /** 子命令黑名单：禁止外发/发布动作（数据出境与"替用户发版"都属于越界操作） */
    private static final Map<String, Set<String>> FORBIDDEN_SUBCOMMANDS = Map.of(
        "git", Set.of("push", "remote", "submodule", "config", "credential"),
        "npm", Set.of("publish", "login", "adduser", "token", "config"),
        "pnpm", Set.of("publish", "login", "adduser"),
        "yarn", Set.of("publish", "login", "npm"),
        "pip", Set.of("upload", "config", "install") // install 会执行包内 setup.py，等同于放开任意代码
    );

    /** 输出里常见的密钥形态，回给模型前统一打码 */
    private static final Pattern[] SECRET_PATTERNS = {
        Pattern.compile("sk-[A-Za-z0-9_-]{16,}"),
        Pattern.compile("AKIA[0-9A-Z]{16}"),
        Pattern.compile("(?i)((?:password|passwd|pwd|secret|token|api[-_]?key|access[-_]?key)"
            + "\\s*[=:]\\s*)(\\S+)")
    };

    /** 输出截断上限 */
    private static final int MAX_OUTPUT_BYTES = 8 * 1024;
    /** 命令超时（秒） */
    private static final long TIMEOUT_SECONDS = 30;

    private final Path rootDirectory;
    private final CodingEventChannel channel;

    public ExecuteCommandTool() {
        this.rootDirectory = Paths.get(System.getProperty("user.dir"), "workspace");
        this.channel = null;
    }

    /**
     * 编程能力专用构造。
     */
    public ExecuteCommandTool(Path root, CodingEventChannel channel) {
        this.rootDirectory = root.toAbsolutePath().normalize();
        this.channel = channel;
    }

    /**
     * 执行命令
     *
     * @param command 完整命令行（如 "npm install" 或 "node -v"）
     * @return 命令输出尾部，失败返回 "Error: ..."
     */
    @Tool(DESCRIPTION)
    public String executeCommand(String command) {
        if (command == null || command.trim().isEmpty()) {
            return "Error: Command cannot be empty";
        }

        // 元字符黑名单校验（引号以外的原始文本）
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c != '"' && c != '\'' && FORBIDDEN_CHARS.indexOf(c) >= 0) {
                return "Error: Command contains forbidden shell character: '" + c + "'";
            }
        }

        // 引号感知拆分：保留 "C:\Program Files\..." 这类含空格的路径
        List<String> parts = splitCommand(command);
        if (parts.isEmpty()) {
            return "Error: Command is empty after split";
        }

        String cmdName = parts.get(0);
        String resolvedCmd = resolveCommand(cmdName);
        if (resolvedCmd == null) {
            return "Error: Command not in whitelist: " + cmdName + ". Allowed: " + ALLOWED_COMMANDS;
        }

        String violation = validateArguments(stripSuffix(cmdName).toLowerCase(Locale.ROOT), parts);
        if (violation != null) {
            log.warn("拒绝执行命令（安全策略）: command={}, reason={}", command, violation);
            return "Error: " + violation;
        }

        List<String> cmdList = new ArrayList<>(parts);
        cmdList.set(0, resolvedCmd);

        if (channel != null) {
            channel.send(CodingSseEvent.thinking("正在执行命令：" + command));
            channel.send(CodingSseEvent.of("cmd", null, command, null, "running"));
        }

        Path logFile = null;
        Process process = null;
        try {
            logFile = createLogFile();
            ProcessBuilder builder = new ProcessBuilder(cmdList);
            builder.directory(rootDirectory.toFile());
            builder.redirectErrorStream(true);
            builder.redirectOutput(logFile.toFile());
            process = ChildProcessSecretSanitizer.start(builder);

            String result;
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                killTree(process);
                String tail = sanitize(readTail(logFile, MAX_OUTPUT_BYTES));
                if (channel != null) {
                    channel.send(CodingSseEvent.of("cmd", null, command,
                        "超时（" + TIMEOUT_SECONDS + "s）\n" + tail, "done"));
                }
                return "Error: command timed out after " + TIMEOUT_SECONDS + "s\n" + tail;
            }

            int exitCode = process.exitValue();
            String output = sanitize(readTail(logFile, MAX_OUTPUT_BYTES));
            if (channel != null) {
                channel.send(CodingSseEvent.of("cmd", null, command, output, "done"));
            }
            result = exitCode == 0 ? output : "Error: exit " + exitCode + "\n" + output;
            return result;

        } catch (InterruptedException ex) {
            if (process != null) {
                killTree(process);
            }
            Thread.currentThread().interrupt();
            return "Error: command interrupted";
        } catch (IOException ex) {
            log.error("Error executing command: {}", command, ex);
            return "Error: " + ex.getMessage();
        } finally {
            if (logFile != null) {
                try {
                    Files.deleteIfExists(logFile);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            }
        }
    }

    /**
     * 参数级安全校验：子命令 / 解释器开关 / 危险字符 / 路径越界。
     *
     * @return null 表示通过，否则返回给调用方的错误说明
     */
    private String validateArguments(String baseCommand, List<String> parts) {
        Set<String> forbiddenFlags = FORBIDDEN_FLAGS.getOrDefault(baseCommand, Set.of());
        Set<String> forbiddenSubs = FORBIDDEN_SUBCOMMANDS.getOrDefault(baseCommand, Set.of());

        for (int i = 1; i < parts.size(); i++) {
            String arg = parts.get(i);
            if (arg.isEmpty()) {
                continue;
            }
            for (int j = 0; j < arg.length(); j++) {
                char c = arg.charAt(j);
                if (FORBIDDEN_CHARS.indexOf(c) >= 0) {
                    return "Argument contains forbidden character: '" + c + "' in \"" + arg + "\"";
                }
            }
            String lower = arg.toLowerCase(Locale.ROOT);
            if (forbiddenFlags.contains(lower)) {
                return "Argument '" + arg + "' is not allowed: interpreter one-liners bypass the command whitelist";
            }
            if (i == 1 && forbiddenSubs.contains(lower)) {
                return "Subcommand '" + arg + "' is not allowed for security reasons";
            }
            String pathViolation = checkPath(arg);
            if (pathViolation != null) {
                return pathViolation;
            }
        }
        return null;
    }

    /**
     * 路径参数必须落在会话工作目录内：绝对路径直接比较，含 .. 的相对路径归一化后比较。
     */
    private String checkPath(String arg) {
        if (arg.startsWith("-")) {
            // 形如 --prefix=/opt/xxx 的选项，拆出取值继续校验
            int eq = arg.indexOf('=');
            if (eq > 0 && eq < arg.length() - 1) {
                return checkPath(arg.substring(eq + 1));
            }
            return null;
        }
        boolean looksLikePath = arg.contains("/") || arg.contains("\\") || arg.contains("..")
            || arg.indexOf(':') == 1;
        if (!looksLikePath) {
            return null;
        }
        try {
            Path candidate = Paths.get(arg);
            Path resolved = candidate.isAbsolute()
                ? candidate.normalize()
                : rootDirectory.resolve(candidate).normalize();
            if (!resolved.startsWith(rootDirectory)) {
                return "Path '" + arg + "' is outside the workspace directory";
            }
        } catch (RuntimeException e) {
            return "Path '" + arg + "' is not a valid path";
        }
        return null;
    }

    /**
     * 解析命令名：白名单匹配，Windows 下按 .cmd/.exe 后缀定位真实可执行文件。
     */
    private String resolveCommand(String cmdName) {
        String base = stripSuffix(cmdName);
        if (!ALLOWED_COMMANDS.contains(base) && !ALLOWED_COMMANDS.contains(cmdName)) {
            return null;
        }
        if (!isWindows()) {
            return cmdName.endsWith(".cmd") || cmdName.endsWith(".exe") || cmdName.endsWith(".bat")
                ? base : cmdName;
        }
        // Windows：优先 .exe，找不到再退回 .cmd（npm/pnpm/yarn 只有 .cmd）
        for (String suffix : new String[]{".exe", ".cmd", ".bat"}) {
            String candidate = base + suffix;
            if (onPath(candidate)) {
                return candidate;
            }
        }
        // 全部找不到时仍然返回 base，让操作系统给出更明确的 no such command 错误
        return base;
    }

    private static boolean onPath(String exeName) {
        String path = System.getenv("PATH");
        if (path == null) {
            return false;
        }
        for (String dir : path.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            try {
                if (Files.isRegularFile(Paths.get(dir, exeName))) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // 非法 PATH 段直接跳过
            }
        }
        return false;
    }

    private String stripSuffix(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String suffix : new String[]{".cmd", ".exe", ".bat"}) {
            if (lower.endsWith(suffix)) {
                return name.substring(0, name.length() - suffix.length());
            }
        }
        return name;
    }

    private boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 引号感知拆分：双引号/单引号内的空白不再作为分隔符，引号本身不进入参数。
     */
    private List<String> splitCommand(String command) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    parts.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            parts.add(cur.toString());
        }
        return parts;
    }

    /**
     * 杀掉整棵进程树：npm/mvn 会派生 node/javac 等孙进程，只杀直接子进程会留下孤儿占 CPU。
     */
    private static void killTree(Process process) {
        try {
            process.descendants().forEach(handle -> {
                try {
                    handle.destroyForcibly();
                } catch (RuntimeException ignored) {
                    // 进程可能已退出
                }
            });
            process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    /**
     * 日志文件放在工作目录下的 .ops 子目录：不落到共享系统临时目录，
     * 避免同机其他账号读到命令输出（其中可能含路径、内网地址等信息）。
     */
    private Path createLogFile() throws IOException {
        Path dir = rootDirectory.resolve(".ops");
        try {
            Files.createDirectories(dir);
            return Files.createTempFile(dir, "cmd-", ".log");
        } catch (IOException e) {
            // 工作目录不可写时退回系统临时目录，保证功能可用
            return Files.createTempFile("coding-cmd-", ".log");
        }
    }

    /**
     * 输出脱敏：把可能出现的密钥替换为 ***，避免进入模型上下文并回流给前端。
     */
    private static String sanitize(String output) {
        if (output == null || output.isEmpty()) {
            return output;
        }
        String result = output;
        result = SECRET_PATTERNS[0].matcher(result).replaceAll("sk-***");
        result = SECRET_PATTERNS[1].matcher(result).replaceAll("AKIA***");
        result = SECRET_PATTERNS[2].matcher(result).replaceAll("$1***");
        return result;
    }

    /**
     * 读取文件尾部，按字符边界解码（原实现按字节截断，会把 UTF-8 中文切成乱码）。
     */
    static String readTail(Path path, int maxBytes) throws IOException {
        if (!Files.exists(path)) {
            return "";
        }
        long size = Files.size(path);
        int bytesToRead = (int) Math.min(size, maxBytes);
        ByteBuffer buffer = ByteBuffer.allocate(bytesToRead);
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ)) {
            channel.position(Math.max(0, size - bytesToRead));
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
                // 读取直到尾部
            }
        }
        int offset = 0;
        int length = buffer.position();
        byte[] bytes = buffer.array();
        // 跳过可能被截断的首个多字节字符
        while (offset < length && (bytes[offset] & 0xC0) == 0x80) {
            offset++;
        }
        return new String(bytes, offset, length - offset, StandardCharsets.UTF_8).trim();
    }

    @Override
    public String getToolName() {
        return "execute_command";
    }

    @Override
    public String getDisplayName() {
        return "执行命令";
    }

    @Override
    public String getDescription() {
        return DESCRIPTION;
    }
}
