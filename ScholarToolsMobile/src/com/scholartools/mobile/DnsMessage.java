package com.scholartools.mobile;

import java.io.ByteArrayOutputStream;
import java.util.List;

/** 极简 DNS 报文解析与构造，仅处理单问题 IPv4/UDP 场景 */
final class DnsMessage {

    static final int TYPE_A = 1;
    static final int TYPE_CNAME = 5;
    static final int TYPE_AAAA = 28;

    static final class Question {
        String name;     // 小写、无末尾点
        int type;
        int qclass;
        int endOffset;   // 问题区结束偏移
    }

    static final class Record {
        String name;
        int type;
        int ttl;
        byte[] rdata;
    }

    private DnsMessage() {
    }

    /** 解析查询报文中的第一个问题，失败返回 null */
    static Question parseQuestion(byte[] data, int len) {
        if (data == null || len < 12) {
            return null;
        }
        int qd = ((data[4] & 0xff) << 8) | (data[5] & 0xff);
        if (qd < 1) {
            return null;
        }
        int off = 12;
        StringBuilder sb = new StringBuilder();
        int guard = 0;
        while (true) {
            if (off >= len || ++guard > 128) {
                return null;
            }
            int l = data[off] & 0xff;
            off++;
            if (l == 0) {
                break;
            }
            if ((l & 0xc0) != 0) {
                return null; // 查询中不应出现压缩指针
            }
            if (off + l > len) {
                return null;
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            for (int i = 0; i < l; i++) {
                sb.append((char) Character.toLowerCase(data[off + i] & 0xff));
            }
            off += l;
            if (sb.length() > 255) {
                return null;
            }
        }
        if (off + 4 > len) {
            return null;
        }
        Question q = new Question();
        q.name = sb.toString();
        q.type = ((data[off] & 0xff) << 8) | (data[off + 1] & 0xff);
        q.qclass = ((data[off + 2] & 0xff) << 8) | (data[off + 3] & 0xff);
        q.endOffset = off + 4;
        return q;
    }

    /** 构造响应报文，records 为 null 表示空应答 */
    static byte[] buildResponse(byte[] query, Question q, int rcode, List<Record> records) {
        int an = records == null ? 0 : records.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        int flags = 0x8180 | (rcode & 0x0f); // QR=1 RD=1 RA=1
        out.write(query, 0, 2);
        out.write((flags >> 8) & 0xff);
        out.write(flags & 0xff);
        out.write(0);
        out.write(1); // QDCOUNT=1
        out.write((an >> 8) & 0xff);
        out.write(an & 0xff);
        out.write(0);
        out.write(0); // NSCOUNT
        out.write(0);
        out.write(0); // ARCOUNT
        out.write(query, 12, q.endOffset - 12);
        if (records != null) {
            for (Record r : records) {
                if (r.name == null || r.name.equalsIgnoreCase(q.name)) {
                    out.write(0xc0);
                    out.write(0x0c); // 指向问题名
                } else {
                    byte[] nm = encodeName(r.name);
                    if (nm == null) {
                        continue;
                    }
                    out.write(nm, 0, nm.length);
                }
                out.write((r.type >> 8) & 0xff);
                out.write(r.type & 0xff);
                out.write(0);
                out.write(1); // IN
                out.write((r.ttl >> 24) & 0xff);
                out.write((r.ttl >> 16) & 0xff);
                out.write((r.ttl >> 8) & 0xff);
                out.write(r.ttl & 0xff);
                out.write((r.rdata.length >> 8) & 0xff);
                out.write(r.rdata.length & 0xff);
                out.write(r.rdata, 0, r.rdata.length);
            }
        }
        return out.toByteArray();
    }

    /** 将域名编码为 DNS 标签格式 */
    static byte[] encodeName(String name) {
        if (name == null) {
            return null;
        }
        String n = name;
        if (n.endsWith(".")) {
            n = n.substring(0, n.length() - 1);
        }
        if (n.isEmpty()) {
            return new byte[]{0};
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String label : n.split("\\.")) {
            byte[] b;
            try {
                b = label.getBytes("US-ASCII");
            } catch (Exception e) {
                return null;
            }
            if (b.length == 0 || b.length > 63) {
                return null;
            }
            out.write(b.length);
            out.write(b, 0, b.length);
        }
        out.write(0);
        return out.toByteArray();
    }

    /** 点分十进制 IPv4 转 4 字节，非法返回 null */
    static byte[] ipv4Bytes(String ip) {
        if (ip == null) {
            return null;
        }
        String[] parts = ip.split("\\.");
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            try {
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) {
                    return null;
                }
                out[i] = (byte) v;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }
}
