package com.scholartools.mobile;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 免 root 的 DNS 分流 VPN 服务：
 * 仅接管发往虚拟 DNS（10.111.222.2）的查询，
 * 清单内域名由 scholar.work 的 DoH 返回中转 IP，其余域名转发上游解析。
 */
public class ScholarVpnService extends VpnService {

    public static final String ACTION_STOP = "com.scholartools.mobile.STOP";
    private static final String TAG = "ScholarVpn";

    private static final String VPN_ADDR = "10.111.222.1";
    private static final String VPN_DNS = "10.111.222.2";
    private static final String DOH_URL = "https://doh.scholar.work/dns-query";
    private static final String DOH_HOST = "doh.scholar.work";
    private static final String[] UPSTREAM_DNS = {"223.5.5.5", "119.29.29.29"};

    /** 推送 / 即时通讯类域名后缀：本来就不在分流清单里，直接走上游 DNS，省掉 DoH 首查延迟 */
    private static final String[] BYPASS_SUFFIXES = {
            "qq.com", "weixin.qq.com", "wx.qq.com", "wechat.com", "weixin.com", "qpic.cn",
            "servicewechat.com", "gtimg.com", "qzone.com", "tencent.com", "tencent-cloud.net",
            "myqcloud.com", "idqqimg.com", "qqurl.com",
            "xiaomi.com", "miui.com", "mi.com", "xiaomi.net", "mipush.com",
            "huawei.com", "hicloud.com", "huaweipush.com", "dbankcloud.com", "dbankcloud.cn",
            "heytapmobi.com", "oppo.com", "coloros.com", "oplus.com", "oppomobile.com",
            "vivo.com.cn", "vivo.com", "meizu.com", "flyme.com", "hihonor.com", "honor.com",
            "dingtalk.com", "feishu.cn", "larksuite.com",
            "mtalk.google.com", "mtalk4.google.com", "android.googleapis.com",
            "apple.com", "icloud.com", "mzstatic.com"
    };

    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    private ParcelFileDescriptor tun;
    private volatile boolean stopping;
    private FileInputStream tunIn;
    private FileOutputStream tunOut;
    private final Object writeLock = new Object();
    private int ipId = 1;
    private ExecutorService workers;

    // ---------- 缓存 ----------

    private static final class DohEntry {
        boolean listed;                       // true 表示 DoH 返回 Status 0（清单内域名）
        List<DnsMessage.Record> records;
        long expireAt;
    }

    private static final class ClassEntry {
        boolean listed;
        long expireAt;
    }

    private final Map<String, DohEntry> dohCache = new ConcurrentHashMap<>();
    private final Map<String, ClassEntry> classCache = new ConcurrentHashMap<>();

    @Override
    public void onCreate() {
        super.onCreate();
        workers = Executors.newFixedThreadPool(12);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopVpn();
            return START_NOT_STICKY;
        }
        startForeground(1, buildNotification());
        if (running) {
            return START_STICKY;
        }
        try {
            Builder b = new Builder();
            b.setSession("ScholarTools");
            b.setMtu(1500);
            b.addAddress(VPN_ADDR, 24);
            b.addDnsServer(VPN_DNS);
            b.addRoute(VPN_DNS, 32); // 只接管 DNS，其余流量按系统默认网络直连
            tun = b.establish();
            if (tun == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (workers == null || workers.isShutdown()) {
                workers = Executors.newFixedThreadPool(12);
            }
            stopping = false;
            running = true;
            tunIn = new FileInputStream(tun.getFileDescriptor());
            tunOut = new FileOutputStream(tun.getFileDescriptor());
            Thread reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    readLoop();
                }
            }, "tun-reader");
            reader.start();
        } catch (Exception e) {
            stopVpn();
        }
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        stopVpn();
    }

    @Override
    public void onDestroy() {
        running = false;
        stopping = true;
        closeTun();
        if (workers != null) {
            workers.shutdownNow();
        }
        super.onDestroy();
    }

    private void stopVpn() {
        running = false;
        stopping = true;
        closeTun();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    private void closeTun() {
        ParcelFileDescriptor pfd;
        synchronized (this) {
            pfd = tun;
            tun = null;
        }
        if (pfd != null) {
            try {
                pfd.close();
            } catch (Exception ignored) {
            }
        }
    }

    private Notification buildNotification() {
        String chId = "scholar_vpn";
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null && nm.getNotificationChannel(chId) == null) {
            NotificationChannel ch = new NotificationChannel(chId, "DNS 分流服务", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, chId)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Scholar Tools 运行中")
                .setContentText("DNS 分流已开启")
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    // ---------- 抓包与回包 ----------

    private void readLoop() {
        byte[] buf = new byte[32767];
        try {
            while (!stopping) {
                int n = tunIn.read(buf);
                if (n <= 0) {
                    continue;
                }
                try {
                    handlePacket(buf, n);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            if (!stopping) {
                Log.w(TAG, "readLoop error", e);
            }
        } finally {
            if (!stopping) {
                stopVpn();
            }
        }
    }

    private void handlePacket(byte[] buf, int n) {
        if (n < 28) {
            return;
        }
        int verIhl = buf[0] & 0xff;
        if ((verIhl >> 4) != 4) {
            return;
        }
        int ihl = (verIhl & 0x0f) * 4;
        if (ihl < 20 || n < ihl + 8) {
            return;
        }
        if ((buf[9] & 0xff) != 17) {
            return; // 只处理 UDP
        }
        int srcPort = ((buf[ihl] & 0xff) << 8) | (buf[ihl + 1] & 0xff);
        int dstPort = ((buf[ihl + 2] & 0xff) << 8) | (buf[ihl + 3] & 0xff);
        if (dstPort != 53) {
            return;
        }
        int udpLen = ((buf[ihl + 4] & 0xff) << 8) | (buf[ihl + 5] & 0xff);
        int dnsLen = udpLen - 8;
        if (dnsLen <= 0 || ihl + udpLen > n) {
            return;
        }
        // IPv4 源/目的地址固定在 IP 头部的 12..19 字节，不能用 IHL 偏移
        final byte[] clientIp = Arrays.copyOfRange(buf, 12, 16);
        final byte[] serverIp = Arrays.copyOfRange(buf, 16, 20);
        final byte[] query = Arrays.copyOfRange(buf, ihl + 8, ihl + 8 + dnsLen);
        final int cPort = srcPort;
        workers.execute(new Runnable() {
            @Override
            public void run() {
                byte[] resp = processQuery(query);
                writeDnsResponse(clientIp, serverIp, cPort, resp);
            }
        });
    }

    private byte[] processQuery(byte[] query) {
        DnsMessage.Question q = DnsMessage.parseQuestion(query, query.length);
        if (q == null) {
            return forwardUpstream(query);
        }
        if (q.qclass != 1) {
            return forwardUpstream(query);
        }
        String name = q.name;
        // 自身 DoH 域名、推送/即时通讯域名直接走上游，避免递归和不必要的 DoH 延迟
        if (name.equals(DOH_HOST) || isBypassDoh(name)) {
            return forwardUpstream(query);
        }
        try {
            if (q.type == DnsMessage.TYPE_A) {
                DohEntry e = dohLookup(name, DnsMessage.TYPE_A);
                if (!e.listed) {
                    return forwardUpstream(query);
                }
                return DnsMessage.buildResponse(query, q, 0, e.records);
            }
            // AAAA 及其它类型（如 HTTPS RR）：复用 A 的分类结果；清单内域名返回空应答，强制 IPv4
            if (isListed(name)) {
                return DnsMessage.buildResponse(query, q, 0, null);
            }
            return forwardUpstream(query);
        } catch (Exception e) {
            Log.w(TAG, "processQuery error", e);
            return forwardUpstream(query);
        }
    }

    private void writeDnsResponse(byte[] clientIp, byte[] serverIp, int clientPort, byte[] dnsResp) {
        if (dnsResp == null || stopping) {
            return;
        }
        FileOutputStream out = tunOut;
        if (out == null) {
            return;
        }
        try {
            int udpLen = 8 + dnsResp.length;
            int total = 20 + udpLen;
            byte[] pkt = new byte[total];
            pkt[0] = 0x45;
            pkt[1] = 0;
            pkt[2] = (byte) (total >> 8);
            pkt[3] = (byte) total;
            int id;
            synchronized (this) {
                ipId = (ipId + 1) & 0xffff;
                id = ipId;
            }
            pkt[4] = (byte) (id >> 8);
            pkt[5] = (byte) id;
            pkt[6] = 0x40; // DF
            pkt[7] = 0;
            pkt[8] = 64;
            pkt[9] = 17;
            System.arraycopy(serverIp, 0, pkt, 12, 4);
            System.arraycopy(clientIp, 0, pkt, 16, 4);
            int csum = ipChecksum(pkt, 0, 20);
            pkt[10] = (byte) (csum >> 8);
            pkt[11] = (byte) csum;
            // UDP 头
            pkt[20] = 0;
            pkt[21] = 53;
            pkt[22] = (byte) (clientPort >> 8);
            pkt[23] = (byte) clientPort;
            pkt[24] = (byte) (udpLen >> 8);
            pkt[25] = (byte) udpLen;
            pkt[26] = 0;
            pkt[27] = 0; // IPv4 下 UDP 校验和可为 0
            System.arraycopy(dnsResp, 0, pkt, 28, dnsResp.length);
            synchronized (writeLock) {
                out.write(pkt);
            }
        } catch (Exception e) {
            Log.w(TAG, "writeDnsResponse error", e);
        }
    }

    private static int ipChecksum(byte[] data, int off, int len) {
        long sum = 0;
        for (int i = 0; i + 1 < len; i += 2) {
            sum += ((data[off + i] & 0xff) << 8) | (data[off + i + 1] & 0xff);
        }
        while ((sum >> 16) != 0) {
            sum = (sum & 0xffff) + (sum >> 16);
        }
        return (int) (~sum & 0xffff);
    }

    /** 当前已连接的 WiFi 网络（优先用它发 DoH / 上游 DNS 请求，避免双开流量时走错网络） */
    private Network pickWifiNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return null;
            }
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    return n;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ---------- 上游转发 ----------

    private byte[] forwardUpstream(byte[] query) {
        for (String server : UPSTREAM_DNS) {
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket();
                Network wifi = pickWifiNetwork();
                if (wifi != null) {
                    wifi.bindSocket(socket);
                } else {
                    protect(socket);
                }
                socket.setSoTimeout(2000);
                InetAddress addr = InetAddress.getByName(server);
                socket.send(new DatagramPacket(query, query.length, addr, 53));
                byte[] rbuf = new byte[4096];
                DatagramPacket rp = new DatagramPacket(rbuf, rbuf.length);
                socket.receive(rp);
                return Arrays.copyOf(rbuf, rp.getLength());
            } catch (Exception ignored) {
            } finally {
                if (socket != null) {
                    socket.close();
                }
            }
        }
        DnsMessage.Question q = DnsMessage.parseQuestion(query, query.length);
        return q == null ? null : DnsMessage.buildResponse(query, q, 2, null);
    }

    // ---------- DoH 查询 ----------

    private DohEntry dohLookup(String name, int type) {
        String key = name + "|" + type;
        long now = System.currentTimeMillis();
        DohEntry cached = dohCache.get(key);
        if (cached != null && cached.expireAt > now) {
            return cached;
        }
        DohEntry entry = fetchDoh(name, type);
        if (dohCache.size() > 4000) {
            dohCache.clear();
        }
        dohCache.put(key, entry);
        return entry;
    }

    private DohEntry fetchDoh(String name, int type) {
        // 只请求 1 次，失败立刻回退上游，避免拖慢推送/消息类域名解析
        HttpURLConnection conn = null;
        try {
                String url = DOH_URL + "?name=" + URLEncoder.encode(name, "UTF-8") + "&type=" + type;
                Network wifi = pickWifiNetwork();
                if (wifi != null) {
                    conn = (HttpURLConnection) wifi.openConnection(new URL(url));
                } else {
                    conn = (HttpURLConnection) new URL(url).openConnection();
                }
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(2500);
                conn.setRequestProperty("Accept", "application/dns-json");
                conn.setRequestProperty("User-Agent", "ScholarToolsAndroid/1.0");
                int httpCode = conn.getResponseCode();
                if (httpCode != 200) {
                    String errBody = "";
                    try {
                        InputStream es = conn.getErrorStream();
                        if (es != null) {
                            errBody = readAll(es);
                        }
                    } catch (Exception ignored) {
                    }
                    if (errBody.length() > 160) {
                        errBody = errBody.substring(0, 160);
                    }
                    throw new IllegalStateException("http " + httpCode + " " + errBody);
                }
                String body = readAll(conn.getInputStream());
                JSONObject j = new JSONObject(body);
                int status = j.optInt("Status", -1);
                long now = System.currentTimeMillis();
                DohEntry e = new DohEntry();
                if (status != 0) {
                    // 非清单域名（REFUSED）等
                    e.listed = false;
                    e.expireAt = now + 300_000L;
                    return e;
                }
                e.listed = true;
                e.records = new ArrayList<>();
                int minTtl = 300;
                JSONArray answers = j.optJSONArray("Answer");
                if (answers != null) {
                    for (int i = 0; i < answers.length(); i++) {
                        JSONObject a = answers.optJSONObject(i);
                        if (a == null) {
                            continue;
                        }
                        int t = a.optInt("type", 0);
                        String data = a.optString("data", "");
                        byte[] rdata;
                        if (t == DnsMessage.TYPE_A) {
                            rdata = DnsMessage.ipv4Bytes(data);
                        } else if (t == DnsMessage.TYPE_CNAME) {
                            rdata = DnsMessage.encodeName(data);
                        } else {
                            continue; // 中转节点只有 IPv4，其它类型忽略
                        }
                        if (rdata == null) {
                            continue;
                        }
                        DnsMessage.Record r = new DnsMessage.Record();
                        String rname = a.optString("name", name);
                        if (rname.endsWith(".")) {
                            rname = rname.substring(0, rname.length() - 1);
                        }
                        int ttl = a.optInt("TTL", 300);
                        r.name = rname;
                        r.type = t;
                        r.ttl = ttl;
                        r.rdata = rdata;
                        e.records.add(r);
                        if (ttl < minTtl) {
                            minTtl = ttl;
                        }
                    }
                }
                if (minTtl < 30) {
                    minTtl = 30;
                }
                if (minTtl > 3600) {
                    minTtl = 3600;
                }
                e.expireAt = now + minTtl * 1000L;
                return e;
        } catch (Exception e) {
            Log.w(TAG, "doh fail " + name + " t=" + type + ": " + e);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        DohEntry e = new DohEntry();
        e.listed = false;
        e.expireAt = System.currentTimeMillis() + 30_000L; // 失败后 30 秒内直接走上游，避免连续重试
        return e;
    }

    private static boolean isBypassDoh(String name) {
        for (String suffix : BYPASS_SUFFIXES) {
            if (name.equals(suffix) || name.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }

    private boolean isListed(String name) {
        long now = System.currentTimeMillis();
        ClassEntry ce = classCache.get(name);
        if (ce != null && ce.expireAt > now) {
            return ce.listed;
        }
        DohEntry e = dohLookup(name, DnsMessage.TYPE_A);
        ClassEntry n = new ClassEntry();
        n.listed = e.listed;
        n.expireAt = e.listed ? Math.min(e.expireAt, now + 600_000L) : e.expireAt;
        if (classCache.size() > 4000) {
            classCache.clear();
        }
        classCache.put(name, n);
        return n.listed;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 65536) {
                break;
            }
        }
        return new String(out.toByteArray(), "UTF-8");
    }
}
