package com.scholartools.mobile;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.RouteInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;

/**
 * 韩师校园网 CAS 认证（移植自 HexBlank/HSTC-campus-login-android，Java 版无第三方依赖）。
 *
 * 关键点：连上校园网 WiFi 但未认证时，系统会把默认网络保持在移动数据上，
 * 所以登录请求必须显式绑定到 WiFi 网络（network.openConnection），并临时把进程绑到 WiFi。
 */
public final class CampusLogin {

    public static final int STATUS_SUCCESS = 1;
    public static final int STATUS_ALREADY_ONLINE = 2;
    public static final int STATUS_NOT_CAMPUS = 3;
    public static final int STATUS_FAILED = 4;

    public static final class Result {
        public final int status;
        public final String message;

        Result(int status, String message) {
            this.status = status;
            this.message = message;
        }
    }

    // 与电脑版保持一致的桌面 UA，服务器按此返回相同页面
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final String CAS_LOGIN = "https://hscas.hstc.edu.cn/cas/login";
    private static final String PUBLIC_KEY_URL = "https://hscas.hstc.edu.cn/cas/jwt/publicKey";
    private static final String PORTAL = "http://192.168.2.34:801/eportal/portal/cas/login";
    private static final String CAMPUS_PROBE = "http://rz.hstc.edu.cn/";

    private static final Pattern EXEC_1 = Pattern.compile("name=\"execution\"[^>]*value=\"([^\"]+)\"");
    private static final Pattern EXEC_2 = Pattern.compile("value=\"([^\"]+)\"[^>]*name=\"execution\"");
    private static final Pattern TITLE = Pattern.compile("<title>(.*?)</title>", Pattern.DOTALL);

    private CampusLogin() {
    }

    /** 执行一次校园网登录：申请 WiFi 网络 → 检测校园网 → CAS 认证 → 通知系统重新验证 */
    public static Result login(Context context, String account, String password) {
        ConnectivityManager cm = (ConnectivityManager) context.getApplicationContext()
                .getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return new Result(STATUS_FAILED, "系统网络服务不可用");
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final Network[] found = new Network[1];
        final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                found[0] = network;
                latch.countDown();
            }

            @Override
            public void onUnavailable() {
                latch.countDown();
            }
        };
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build();
        try {
            // 不要求 VALIDATED：未认证的校园网 WiFi 也能拿到
            cm.requestNetwork(request, callback, 5000);
            latch.await(5500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            // 超时或申请失败按未连接 WiFi 处理
        }
        if (found[0] == null) {
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Exception ignored) {
            }
            return new Result(STATUS_FAILED, "未检测到已连接的 WiFi，请先连接校园网 WiFi");
        }

        Network previous = cm.getBoundNetworkForProcess();
        try {
            // 登录期间临时把进程绑到 WiFi 兜底
            cm.bindProcessToNetwork(found[0]);
            Http probeHttp = new Http(found[0], 5);
            if (!isCampusNetwork(probeHttp)) {
                return new Result(STATUS_NOT_CAMPUS, "当前 WiFi 不是校园网（校内认证地址不可达）");
            }
            Http http = new Http(found[0], 10);
            try {
                String[] net = localNetInfo(cm, found[0]);
                String loginUrl = buildLoginUrl(net[0], net[1], net[2]);

                HttpResp page = http.exchange("GET", loginUrl, null);
                if (page.code != 200) {
                    return new Result(STATUS_FAILED, "打开 CAS 登录页失败（HTTP " + page.code + "）");
                }
                String execution = extractExecution(page.body);
                if (execution == null) {
                    return new Result(STATUS_FAILED, "登录页解析失败（未找到 execution 标识）");
                }

                HttpResp keyResp = http.exchange("GET", PUBLIC_KEY_URL, null);
                if (keyResp.code != 200) {
                    return new Result(STATUS_FAILED, "获取 CAS 公钥失败（HTTP " + keyResp.code + "）");
                }
                String encrypted = encryptPassword(password, keyResp.body.trim());

                String form = "username=" + urlEncode(account)
                        + "&password=" + urlEncode(encrypted)
                        + "&currentMenu=1&_eventId=submit&submit=Login1&failN=0"
                        + "&execution=" + urlEncode(execution);
                HttpResp resp = http.exchange("POST", loginUrl, form);
                Result result;
                if (resp.code == 401) {
                    result = new Result(STATUS_FAILED, "账号或密码错误");
                } else {
                    result = judgeByTitle(resp.body);
                }
                if (result.status == STATUS_SUCCESS || result.status == STATUS_ALREADY_ONLINE) {
                    try {
                        // 通知系统重新做联网验证，WiFi 更快恢复为可上网
                        cm.reportNetworkConnectivity(found[0], true);
                    } catch (Exception ignored) {
                    }
                }
                return result;
            } catch (UnknownHostException e) {
                return new Result(STATUS_FAILED, "域名解析失败：" + e.getMessage()
                        + "。若开启了「私人 DNS」，请改为「自动」或「关闭」后重试");
            } catch (SocketTimeoutException e) {
                return new Result(STATUS_FAILED, "网络请求超时，请确认已连接校园网 WiFi 后重试");
            } catch (IOException e) {
                return new Result(STATUS_FAILED, "网络请求失败：" + e.getMessage());
            } catch (Exception e) {
                return new Result(STATUS_FAILED, "未知错误：" + e.getMessage());
            }
        } finally {
            try {
                cm.bindProcessToNetwork(previous);
            } catch (Exception ignored) {
            }
            try {
                cm.unregisterNetworkCallback(callback);
            } catch (Exception ignored) {
            }
        }
    }

    /** 5 秒内访问校内认证页能拿到任意 HTTP 响应即视为在校园网（未登录时可能 302 到认证页） */
    private static boolean isCampusNetwork(Http probeHttp) {
        try {
            HttpResp r = probeHttp.exchange("GET", CAMPUS_PROBE, null);
            return r.code > 0 && r.code < 500;
        } catch (Exception e) {
            return false;
        }
    }

    /** 读取 WiFi 网卡的 IPv4、MAC、默认网关 */
    private static String[] localNetInfo(ConnectivityManager cm, Network network) {
        String ip = "0.0.0.0";
        String mac = "000000000000";
        String gateway = "0.0.0.0";
        LinkProperties lp = cm.getLinkProperties(network);
        if (lp != null) {
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof Inet4Address) {
                    ip = la.getAddress().getHostAddress();
                    break;
                }
            }
            for (RouteInfo r : lp.getRoutes()) {
                if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) {
                    gateway = r.getGateway().getHostAddress();
                    break;
                }
            }
            mac = macOf(lp.getInterfaceName());
        }
        return new String[]{ip, mac, gateway};
    }

    /** Android 10+ 普通应用读不到 MAC，此时用占位值 000000000000 */
    private static String macOf(String interfaceName) {
        try {
            if (interfaceName == null) {
                return "000000000000";
            }
            NetworkInterface nif = NetworkInterface.getByName(interfaceName);
            byte[] addr = nif == null ? null : nif.getHardwareAddress();
            if (addr == null || addr.length != 6) {
                return "000000000000";
            }
            boolean nonzero = false;
            StringBuilder sb = new StringBuilder();
            for (byte b : addr) {
                if (b != 0) {
                    nonzero = true;
                }
                sb.append(String.format("%02x", b & 0xff));
            }
            return nonzero ? sb.toString() : "000000000000";
        } catch (Exception e) {
            return "000000000000";
        }
    }

    /** state 串：1|0|IP||MAC||网关|接入点|，Base64 后作为门户参数，门户地址再作为 CAS 的 service 参数 */
    private static String buildLoginUrl(String ip, String mac, String gateway) {
        String ap = "UNKNOWN-AP";
        if ("192.168.2.33".equals(gateway)) {
            ap = "CORE-RG-N18012";
        } else if ("10.0.0.1".equals(gateway)) {
            ap = "CORE-ROUTER-2";
        } else if ("172.16.0.1".equals(gateway)) {
            ap = "BACKUP-AP";
        }
        String state = "1|0|" + ip + "||" + mac + "||" + gateway + "|" + ap + "|";
        String stateB64 = Base64.getEncoder().encodeToString(state.getBytes(StandardCharsets.UTF_8));
        String service = PORTAL + "?state=" + stateB64;
        return CAS_LOGIN + "?service=" + urlEncode(service);
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String extractExecution(String html) {
        if (html == null) {
            return null;
        }
        Matcher m = EXEC_1.matcher(html);
        if (m.find()) {
            return m.group(1);
        }
        m = EXEC_2.matcher(html);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    private static Result judgeByTitle(String html) {
        Matcher m = TITLE.matcher(html == null ? "" : html);
        if (!m.find()) {
            return new Result(STATUS_FAILED, "服务器响应异常（未找到页面标题）");
        }
        String title = m.group(1).trim();
        if ("认证成功页".equals(title)) {
            return new Result(STATUS_SUCCESS, "校园网认证成功");
        }
        if ("信息页".equals(title)) {
            return new Result(STATUS_ALREADY_ONLINE, "已经在线，无需重复登录");
        }
        return new Result(STATUS_FAILED, "认证异常：" + title);
    }

    // ---------- RSA 密码加密 ----------

    /** RSA PKCS#1 v1.5 加密，Base64 后加 __RSA__ 前缀（与服务器约定一致） */
    private static String encryptPassword(String password, String publicKeyText) throws Exception {
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, parsePublicKey(publicKeyText));
        byte[] encrypted = cipher.doFinal(password.getBytes(StandardCharsets.UTF_8));
        return "__RSA__" + Base64.getEncoder().encodeToString(encrypted);
    }

    /** 支持 PEM（BEGIN PUBLIC KEY / BEGIN RSA PUBLIC KEY）以及不带头尾的 Base64 */
    private static PublicKey parsePublicKey(String text) throws Exception {
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\\r?\\n")) {
            if (line.trim().startsWith("-----")) {
                continue;
            }
            body.append(line.replaceAll("\\s+", ""));
        }
        byte[] der = Base64.getDecoder().decode(body.toString());
        KeyFactory factory = KeyFactory.getInstance("RSA");
        try {
            return factory.generatePublic(new X509EncodedKeySpec(der));
        } catch (InvalidKeySpecException e) {
            // PKCS#1 格式：SEQUENCE { INTEGER 模数, INTEGER 公钥指数 }
            int[] pos = {0};
            if (der[pos[0]++] != 0x30) {
                throw new IllegalArgumentException("公钥格式错误：不是 SEQUENCE");
            }
            readDerLength(der, pos);
            if (der[pos[0]++] != 0x02) {
                throw new IllegalArgumentException("公钥格式错误：不是 INTEGER");
            }
            int modLen = readDerLength(der, pos);
            BigInteger mod = new BigInteger(Arrays.copyOfRange(der, pos[0], pos[0] + modLen));
            pos[0] += modLen;
            if (der[pos[0]++] != 0x02) {
                throw new IllegalArgumentException("公钥格式错误：不是 INTEGER");
            }
            int expLen = readDerLength(der, pos);
            BigInteger exp = new BigInteger(Arrays.copyOfRange(der, pos[0], pos[0] + expLen));
            return factory.generatePublic(new RSAPublicKeySpec(mod, exp));
        }
    }

    private static int readDerLength(byte[] data, int[] pos) {
        int first = data[pos[0]++] & 0xFF;
        if (first < 0x80) {
            return first;
        }
        int len = 0;
        int n = first & 0x7F;
        for (int i = 0; i < n; i++) {
            len = (len << 8) | (data[pos[0]++] & 0xFF);
        }
        return len;
    }

    // ---------- 绑定到 WiFi 的 HTTP 客户端（带内存 Cookie 和手动跟随重定向） ----------

    private static final class HttpResp {
        int code;
        String body;
        String location;
    }

    private static final class Http {
        private final Network network;
        private final int timeoutSec;
        /** host -> (cookie 名 -> 值)，只在本次登录内存中有效 */
        private final Map<String, Map<String, String>> cookies = new HashMap<>();

        Http(Network network, int timeoutSec) {
            this.network = network;
            this.timeoutSec = timeoutSec;
        }

        /** 自动跟随 3xx（含 HTTPS→HTTP 跨协议跳转），返回最终响应 */
        HttpResp exchange(String method, String urlStr, String formBody) throws IOException {
            String curMethod = method;
            String curBody = formBody;
            String curUrl = urlStr;
            for (int i = 0; i < 6; i++) {
                URL url = new URL(curUrl);
                HttpResp r = once(curMethod, url, curBody);
                boolean redirect = r.code == 301 || r.code == 302 || r.code == 303
                        || r.code == 307 || r.code == 308;
                if (!redirect) {
                    return r;
                }
                if (r.location == null || r.location.isEmpty()) {
                    return r;
                }
                curUrl = new URL(url, r.location).toString();
                if ("POST".equals(curMethod) && r.code != 307 && r.code != 308) {
                    curMethod = "GET";
                    curBody = null;
                }
            }
            throw new IOException("重定向次数过多");
        }

        private HttpResp once(String method, URL url, String formBody) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) network.openConnection(url);
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutSec * 1000);
            conn.setReadTimeout(timeoutSec * 1000);
            conn.setRequestProperty("User-Agent", UA);
            String cookie = cookieHeader(url.getHost());
            if (!cookie.isEmpty()) {
                conn.setRequestProperty("Cookie", cookie);
            }
            if (formBody != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                OutputStream os = conn.getOutputStream();
                os.write(formBody.getBytes(StandardCharsets.UTF_8));
                os.close();
            }
            int code = conn.getResponseCode();
            saveCookies(url.getHost(), conn.getHeaderFields());
            HttpResp r = new HttpResp();
            r.code = code;
            r.location = conn.getHeaderField("Location");
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            r.body = in == null ? "" : readAll(in, conn.getContentType());
            conn.disconnect();
            return r;
        }

        private String cookieHeader(String host) {
            List<String> pairs = new ArrayList<>();
            for (Map.Entry<String, Map<String, String>> e : cookies.entrySet()) {
                String k = e.getKey();
                if (host.equals(k) || host.endsWith("." + k)) {
                    for (Map.Entry<String, String> c : e.getValue().entrySet()) {
                        pairs.add(c.getKey() + "=" + c.getValue());
                    }
                }
            }
            return join(pairs, "; ");
        }

        private void saveCookies(String host, Map<String, List<String>> headers) {
            if (headers == null) {
                return;
            }
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) {
                    continue;
                }
                for (String raw : e.getValue()) {
                    int semi = raw.indexOf(';');
                    String pair = (semi >= 0 ? raw.substring(0, semi) : raw).trim();
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String name = pair.substring(0, eq).trim();
                    String value = pair.substring(eq + 1).trim();
                    Map<String, String> jar = cookies.get(host);
                    if (jar == null) {
                        jar = new HashMap<>();
                        cookies.put(host, jar);
                    }
                    jar.put(name, value);
                }
            }
        }
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(s);
        }
        return sb.toString();
    }

    private static String readAll(InputStream in, String contentType) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            String charset = "UTF-8";
            if (contentType != null) {
                String lower = contentType.toLowerCase(Locale.US);
                int idx = lower.indexOf("charset=");
                if (idx >= 0) {
                    String cs = contentType.substring(idx + 8).trim();
                    int semi = cs.indexOf(';');
                    if (semi >= 0) {
                        cs = cs.substring(0, semi);
                    }
                    cs = cs.replace("\"", "").trim();
                    if (!cs.isEmpty()) {
                        charset = cs;
                    }
                }
            }
            return bos.toString(charset);
        } finally {
            in.close();
        }
    }
}
