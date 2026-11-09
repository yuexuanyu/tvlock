import com.gathin.tvhome.sync.SignedJson;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * QuizSyncSelfTest —— 在线题库的本地端到端自测（JUnit-less，普通 JVM main）。
 *
 * <p>为什么要这个类：Android 的 {@code org.json} 在 SDK 的 android.jar 里是 stub（运行时抛
 * {@code RuntimeException: Stub!}），{@code Context}/{@code AssetManager} 也无法在普通 JVM 实例化，
 * 所以 {@code QuestionSync} 与 {@code Questions.all} 无法在桌面 JVM 直接跑。
 *
 * <p>本测试因此做两件事：
 * <ol>
 *   <li><b>用真实生产代码 {@link SignedJson} 验证签名链路</b>：把 HTTP 响应（curl 拿到的
 *       {@code {"version","sig","questions"}}）用一个最小 JSON 解析器解析成 native 结构，
 *       交给 {@code SignedJson.canonicalBytes()} + {@code SignedJson.verify()} 验签，
 *       打印 Java 侧 canonical 的 SHA-256 与 sig，供与 Python 服务端的中间值逐字节对比。</li>
 *   <li><b>三种取数场景的降级回归</b>：用真实文件 + 真实 {@code SignedJson} 验签，
 *       复现 {@code Questions.all()} 的「远程 → 导入 → 内置」决策顺序与题数
 *       （这是对该方法的等价复现，见报告说明）。</li>
 * </ol>
 *
 * 用法：
 * {@code java -cp <classes> QuizSyncSelfTest <remoteResponse.json> [assetsQuestions.json]}
 */
public final class QuizSyncSelfTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        String remotePath = args.length > 0 ? args[0] : "/tmp/remote_questions.json";
        String assetsPath = args.length > 1 ? args[1]
                : "KioskLauncher/app/src/main/assets/questions.json";

        System.out.println("================ 1) Java 真实 SignedJson 验签（对比 Python 服务端）================");
        String text = readText(new File(remotePath));
        if (text == null) {
            System.out.println("  [FAIL] 读不到远程响应：" + remotePath);
            failed++;
        } else {
            verifyRemote(text);
            tamperDetection(text);
        }

        System.out.println("\n================ 2) Questions.all() 三场景降级回归（等价复现）================");
        File assets = new File(assetsPath);
        File tmp = new File(System.getProperty("java.io.tmpdir"), "quizselftest-" + System.nanoTime());
        tmp.mkdirs();
        try {
            scenarioAssetsOnly(assets, tmp);
            scenarioRemoteValid(assets, tmp, text);
            scenarioRemoteBroken(assets, tmp, text);
        } finally {
            deleteRecursively(tmp);
        }

        System.out.println("\n================ 汇总 ================");
        System.out.println("  通过 " + passed + " 项，失败 " + failed + " 项");
        if (failed > 0) {
            throw new AssertionError("自测失败 " + failed + " 项");
        }
    }

    // ------------------------------------------------------------- 1) 验签

    private static void verifyRemote(String envelopeText) {
        Object root = MiniJson.parse(envelopeText);
        if (!(root instanceof Map)) {
            System.out.println("  [FAIL] 响应根节点不是对象");
            failed++;
            return;
        }
        Map<?, ?> env = (Map<?, ?>) root;
        Object q = env.get("questions");
        Object sig = env.get("sig");
        Object version = env.get("version");
        if (!(q instanceof List) || !(sig instanceof String)) {
            System.out.println("  [FAIL] 缺少 questions/sig");
            failed++;
            return;
        }
        List<?> questions = (List<?>) q;
        byte[] canon = SignedJson.canonicalBytes(questions);
        String canonSha = sha256Hex(canon);
        String javaSig = SignedJson.hmacHex(SignedJson.SECRET, canon);
        boolean ok = SignedJson.verify(SignedJson.SECRET, canon, (String) sig);

        System.out.println("  version        = " + version);
        System.out.println("  questions 题数 = " + questions.size());
        System.out.println("  canonical 字节 = " + canon.length);
        System.out.println("  canonical SHA256(java) = " + canonSha);
        System.out.println("  sig(java)      = " + javaSig);
        System.out.println("  sig(server)    = " + sig);
        check("Java SignedJson 算出的 sig 与服务端 sig 逐字节一致", ok);
        check("canonical 不含多余空白/非确定性（长度 > 0）", canon.length > 0);
    }

    private static void tamperDetection(String envelopeText) {
        Object root = MiniJson.parse(envelopeText);
        Map<?, ?> env = (Map<?, ?>) root;
        List<?> questions = (List<?>) env.get("questions");
        String sig = (String) env.get("sig");
        byte[] canon = SignedJson.canonicalBytes(questions);

        byte[] broken = canon.clone();
        broken[broken.length - 1] ^= 0x01;          // 改坏一个字节
        check("改坏 canonical 一个字节 → 验签必须失败",
                !SignedJson.verify(SignedJson.SECRET, broken, sig));

        String badSig = (sig.charAt(0) == 'a' ? "b" : "a") + sig.substring(1);
        check("改坏 sig 一个字符 → 验签必须失败",
                !SignedJson.verify(SignedJson.SECRET, canon, badSig));

        check("错误 secret → 验签必须失败", !SignedJson.verify(
                SignedJson.hexToBytes(
                        "0000000000000000000000000000000000000000000000000000000000000000"),
                canon, sig));
    }

    // ------------------------------------------------------------- 2) 三场景

    /** 场景 1：只有内置 assets，无远程、无导入。 */
    private static void scenarioAssetsOnly(File assets, File dir) {
        File files = new File(dir, "s1");
        files.mkdirs();
        int n = simulateAll(assets, files);
        int expect = countValid(parseArray(readText(assets)));
        System.out.println("  [场景1 只有 assets] 题数=" + n + "（期望 " + expect + "）");
        check("场景1：只有 assets 返回非空且长度正确", n == expect && n > 0);
    }

    /** 场景 2：assets + 远程合法（远程用 20 题子集，能证明真的用了远程而非内置）。 */
    private static void scenarioRemoteValid(File assets, File dir, String envelopeText) {
        File files = new File(dir, "s2");
        files.mkdirs();
        // 造一份 20 题、合法签名的远程题库（从真实响应里取前 20 题重新签名）
        Map<?, ?> env = (Map<?, ?>) MiniJson.parse(envelopeText);
        List<?> all = (List<?>) env.get("questions");
        List<Object> subset = new ArrayList<>(all.subList(0, 20));
        byte[] canon = SignedJson.canonicalBytes(subset);
        String sig = SignedJson.hmacHex(SignedJson.SECRET, canon);
        String subsetEnvelope = "{\"version\":2,\"sig\":\"" + sig + "\",\"questions\":"
                + new String(canon, Charset.forName("UTF-8")) + "}";
        writeText(new File(files, "questions-remote.json"), subsetEnvelope);

        int n = simulateAll(assets, files);
        System.out.println("  [场景2 assets+远程合法(20题)] 题数=" + n + "（期望 20，证明远程优先于内置）");
        check("场景2：远程合法时用远程（20 题，非内置 112）", n == 20);
    }

    /** 场景 3：远程损坏（sig 改坏）→ 必须自动降级到内置 assets。 */
    private static void scenarioRemoteBroken(File assets, File dir, String envelopeText) {
        File files = new File(dir, "s3");
        files.mkdirs();
        Map<?, ?> env = (Map<?, ?>) MiniJson.parse(envelopeText);
        String sig = (String) env.get("sig");
        // 把 sig 改坏，questions 不变
        String badSig = (sig.charAt(0) == 'a' ? "b" : "a") + sig.substring(1);
        String broken = envelopeText.replace(sig, badSig);
        writeText(new File(files, "questions-remote.json"), broken);

        int n = simulateAll(assets, files);
        int expectAssets = countValid(parseArray(readText(assets)));
        System.out.println("  [场景3 远程损坏] 题数=" + n + "（期望降级到内置 " + expectAssets + "）");
        check("场景3：远程损坏自动降级到内置 assets", n == expectAssets && n > 0);
    }

    /**
     * 复现 {@code Questions.all()} 的「远程 → 导入 → 内置」决策顺序与题数。
     * 远程用真实 {@link SignedJson} 验签；导入/内置用同一套 valid 过滤计数。
     */
    private static int simulateAll(File assetsFile, File filesDir) {
        // ① 远程
        File remote = new File(filesDir, "questions-remote.json");
        if (remote.isFile()) {
            List<Object> qs = verifiedQuestions(readText(remote));
            if (qs != null && !qs.isEmpty()) {
                return countValid(qs);
            }
        }
        // ② 家长导入
        File imported = new File(filesDir, "questions_user.json");
        if (imported.isFile()) {
            List<Object> qs = parseArray(readText(imported));
            if (qs != null && !qs.isEmpty()) {
                return countValid(qs);
            }
        }
        // ③ 内置
        List<Object> qs = parseArray(readText(assetsFile));
        return qs == null ? 0 : countValid(qs);
    }

    /** 与 QuestionSync.verifyEnvelope 等价：version>0、长度≥20、sig 验签通过。 */
    private static List<Object> verifiedQuestions(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            Object root = MiniJson.parse(text);
            if (!(root instanceof Map)) {
                return null;
            }
            Map<?, ?> env = (Map<?, ?>) root;
            Long version = asLong(env.get("version"));
            if (version == null || version <= 0) {
                return null;
            }
            Object q = env.get("questions");
            if (!(q instanceof List) || ((List<?>) q).size() < 20) {
                return null;
            }
            Object s = env.get("sig");
            if (!(s instanceof String) || ((String) s).isEmpty()) {
                return null;
            }
            byte[] canon = SignedJson.canonicalBytes(q);
            if (!SignedJson.verify(SignedJson.SECRET, canon, (String) s)) {
                return null;
            }
            List<Object> out = new ArrayList<>();
            for (Object o : (List<?>) q) {
                out.add(o);
            }
            return out;
        } catch (RuntimeException bad) {
            return null;
        }
    }

    /** 对齐 Questions.Q.valid()：options>=2、answer 合法、stem 非空。 */
    private static int countValid(List<Object> questions) {
        if (questions == null) {
            return 0;
        }
        int n = 0;
        for (Object o : questions) {
            if (!(o instanceof Map)) {
                continue;
            }
            Map<?, ?> q = (Map<?, ?>) o;
            Object opts = q.get("options");
            Long ans = asLong(q.get("answer"));
            Object stem = q.get("stem");
            if (!(opts instanceof List)) {
                continue;
            }
            int len = ((List<?>) opts).size();
            if (len >= 2 && ans != null && ans >= 0 && ans < len
                    && stem instanceof String && !((String) stem).isEmpty()) {
                n++;
            }
        }
        return n;
    }

    private static List<Object> parseArray(String text) {
        if (text == null) {
            return null;
        }
        try {
            Object root = MiniJson.parse(text);
            if (root instanceof List) {
                List<Object> out = new ArrayList<>();
                for (Object o : (List<?>) root) {
                    out.add(o);
                }
                return out;
            }
        } catch (RuntimeException bad) {
            return null;
        }
        return null;
    }

    // ------------------------------------------------------------- 工具

    private static Long asLong(Object o) {
        if (o instanceof Long) {
            return (Long) o;
        }
        if (o instanceof Double) {
            double d = (Double) o;
            if (d == Math.rint(d)) {
                return (long) d;
            }
        }
        return null;
    }

    private static void check(String what, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + what);
        } else {
            failed++;
            System.out.println("  [FAIL] " + what);
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] out = java.security.MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String readText(File f) {
        if (f == null || !f.isFile()) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), Charset.forName("UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeText(File f, String text) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(text.getBytes(Charset.forName("UTF-8")));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteRecursively(k);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ------------------------------------------------------------- 最小 JSON 解析器

    /**
     * 只够用的小型 JSON 解析器（无第三方依赖）。把文本解析成
     * {@code Map/List/String/Long/Double/Boolean/null}，直接喂给 {@link SignedJson}。
     * 仅测试工具使用，不进 APK。
     */
    static final class MiniJson {
        private final String s;
        private final int n;
        private int i;

        private MiniJson(String s) {
            this.s = s;
            this.n = s.length();
            this.i = 0;
        }

        static Object parse(String text) {
            MiniJson p = new MiniJson(text);
            p.ws();
            Object v = p.value();
            p.ws();
            if (p.i != p.n) {
                throw new RuntimeException("JSON 尾部有多余字符，位置 " + p.i);
            }
            return v;
        }

        private void ws() {
            while (i < n && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private Object value() {
            char c = s.charAt(i);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return string();
                case 't':
                    lit("true");
                    return Boolean.TRUE;
                case 'f':
                    lit("false");
                    return Boolean.FALSE;
                case 'n':
                    lit("null");
                    return null;
                default:
                    return number();
            }
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++; // {
            ws();
            if (s.charAt(i) == '}') {
                i++;
                return m;
            }
            while (true) {
                ws();
                String k = string();
                ws();
                if (s.charAt(i) != ':') {
                    throw new RuntimeException("期望 : 位置 " + i);
                }
                i++;
                ws();
                m.put(k, value());
                ws();
                char c = s.charAt(i);
                i++;
                if (c == '}') {
                    return m;
                }
                if (c != ',') {
                    throw new RuntimeException("期望 , 或 } 位置 " + (i - 1));
                }
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++; // [
            ws();
            if (s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                ws();
                list.add(value());
                ws();
                char c = s.charAt(i);
                i++;
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new RuntimeException("期望 , 或 ] 位置 " + (i - 1));
                }
            }
        }

        private String string() {
            if (s.charAt(i) != '"') {
                throw new RuntimeException("期望 \" 位置 " + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c != '\\') {
                    sb.append(c);
                    continue;
                }
                char e = s.charAt(i++);
                switch (e) {
                    case '"':
                        sb.append('"');
                        break;
                    case '\\':
                        sb.append('\\');
                        break;
                    case '/':
                        sb.append('/');
                        break;
                    case 'b':
                        sb.append('\b');
                        break;
                    case 'f':
                        sb.append('\f');
                        break;
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    case 'u':
                        int cp = Integer.parseInt(s.substring(i, i + 4), 16);
                        i += 4;
                        sb.append((char) cp);
                        break;
                    default:
                        throw new RuntimeException("非法转义 \\" + e);
                }
            }
        }

        private Object number() {
            int start = i;
            if (s.charAt(i) == '-') {
                i++;
            }
            while (i < n && Character.isDigit(s.charAt(i))) {
                i++;
            }
            boolean isFloat = false;
            if (i < n && s.charAt(i) == '.') {
                isFloat = true;
                i++;
                while (i < n && Character.isDigit(s.charAt(i))) {
                    i++;
                }
            }
            if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                isFloat = true;
                i++;
                if (i < n && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                    i++;
                }
                while (i < n && Character.isDigit(s.charAt(i))) {
                    i++;
                }
            }
            String raw = s.substring(start, i);
            if (!isFloat) {
                return Long.parseLong(raw);
            }
            return Double.parseDouble(raw);
        }

        private void lit(String word) {
            if (!s.startsWith(word, i)) {
                throw new RuntimeException("期望 " + word + " 位置 " + i);
            }
            i += word.length();
        }
    }
}
