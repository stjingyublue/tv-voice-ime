package com.xgimiZ4xp.voiceime;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 简易 adb 客户端：连本机 127.0.0.1:5555，以 shell 身份执行一条命令。
 * 用途：App 自身不能调 su（本机 su 只允许 shell/root），
 * 但设备上的 adbd 就是 shell 身份，绕一层即可拿到 root 能力。
 */
public class AdbBridge {

    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_CLSE = 0x45534c43;
    static final int A_WRTE = 0x45545257;

    /** 执行命令，返回输出（失败返回 null） */
    public static String run(String cmd) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
            s.setSoTimeout(8000);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            DataInputStream in = new DataInputStream(s.getInputStream());

            send(out, A_CNXN, 0x01000000, 4096, "host::\0".getBytes("UTF-8"));

            boolean connected = false;
            boolean opened = false;
            int localId = 1;
            int remoteId = 0;
            StringBuilder sb = new StringBuilder();
            byte[] buf = new byte[65536];

            while (true) {
                if (!connected) {
                    int cmdId = readInt(in);
                    int arg0 = readInt(in);
                    int arg1 = readInt(in);
                    int len = readInt(in);
                    readInt(in); // crc
                    int magic = readInt(in);
                    if ((cmdId ^ 0xffffffff) != magic) return null;
                    if (len > 0 || cmdId == A_WRTE) in.readFully(buf, 0, len);
                    if (cmdId == A_CNXN) {
                        connected = true;
                        send(out, A_OPEN, localId, 0, ("shell:" + cmd + "\0").getBytes("UTF-8"));
                    } else if (cmdId == A_AUTH) {
                        return null; // 需要密钥认证，放弃
                    }
                } else {
                    int cmdId = readInt(in);
                    int arg0 = readInt(in);
                    int arg1 = readInt(in);
                    int len = readInt(in);
                    readInt(in);
                    int magic = readInt(in);
                    if ((cmdId ^ 0xffffffff) != magic) return null;
                    if (cmdId == A_OKAY) {
                        remoteId = arg0;
                        opened = true;
                        if (len > 0) in.readFully(buf, 0, len);
                    } else if (cmdId == A_WRTE) {
                        in.readFully(buf, 0, len);
                        sb.append(new String(buf, 0, len, "UTF-8"));
                        send(out, A_OKAY, arg1 > 0 ? arg1 : localId, remoteId, new byte[0]);
                    } else if (cmdId == A_CLSE) {
                        if (len > 0) in.readFully(buf, 0, len);
                        break;
                    } else if (cmdId == A_AUTH) {
                        return null;
                    } else if (len > 0) {
                        in.readFully(buf, 0, len);
                    }
                    if (!opened && len == 0) {
                        // 继续等 OKAY
                    }
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (s != null) s.close(); } catch (Throwable t) { }
        }
    }

    static void send(DataOutputStream out, int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        int crc = 0;
        for (int i = 0; i < len; i++) crc += data[i] & 0xFF;
        out.writeInt(Integer.reverseBytes(cmd));
        out.writeInt(Integer.reverseBytes(arg0));
        out.writeInt(Integer.reverseBytes(arg1));
        out.writeInt(Integer.reverseBytes(len));
        out.writeInt(Integer.reverseBytes(crc));
        out.writeInt(Integer.reverseBytes(cmd ^ 0xffffffff));
        if (len > 0) out.write(data);
        out.flush();
    }

    static int readInt(DataInputStream in) throws Exception {
        return Integer.reverseBytes(in.readInt());
    }
}
