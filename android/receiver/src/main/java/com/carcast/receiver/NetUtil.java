package com.carcast.receiver;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 网络小工具：拿本机地址、算广播地址。 */
public final class NetUtil {

    private NetUtil() {
    }

    public static String getLocalIpv4() {
        for (String ip : getAllIpv4()) {
            if (!ip.startsWith("127.")) {
                return ip;
            }
        }
        return "0.0.0.0";
    }

    public static List<String> getAllIpv4() {
        List<String> result = new ArrayList<String>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        result.add(addr.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public static List<InetAddress> getBroadcastAddresses() {
        List<InetAddress> list = new ArrayList<InetAddress>();
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (java.net.InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    if (ia.getBroadcast() != null) {
                        list.add(ia.getBroadcast());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        if (list.isEmpty()) {
            try {
                list.add(InetAddress.getByName("255.255.255.255"));
            } catch (Exception ignored) {
            }
        }
        return list;
    }
}