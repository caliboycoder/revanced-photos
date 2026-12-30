package dev.revancedphotos.pixeltools;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;

import java.net.InetAddress;
import java.net.URL;
import java.util.Locale;

/**
 * Android 17 blocks an app's connections to devices on the home network until the user allows "Nearby
 * devices". Photos declares the permission; this asks for it the first time a link or server points at a
 * private address. No effect on older Android.
 */
final class LocalNetwork {
    private LocalNetwork() {}

    static final String PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK";
    static final int REQUEST_CODE = 4217;

    /** True for host names and addresses on the local network: 10.x, 172.16-31.x, 192.168.x, 169.254.x, fc00::/7, *.local and plain names. */
    static boolean isLocalHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") || h.endsWith(".internal")) return true;
        if (h.equals("localhost")) return true;
        if (isIpLiteral(h)) {
            try {
                InetAddress a = InetAddress.getByName(h);
                return a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress() || isUniqueLocalIpv6(a);
            } catch (java.net.UnknownHostException e) {
                return false;
            }
        }
        // A name without a dot is a machine on the local network.
        return h.indexOf('.') < 0 && h.indexOf(':') < 0;
    }

    private static boolean isIpLiteral(String h) {
        if (h.indexOf(':') >= 0) return true;
        String[] parts = h.split("\\.");
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) if (!Character.isDigit(part.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isUniqueLocalIpv6(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 16 && (b[0] & 0xfe) == 0xfc;
    }

    static boolean needsPermission(Activity activity, URL url) {
        return Build.VERSION.SDK_INT >= 36 && isLocalHost(url.getHost()) && !hasPermission(activity);
    }

    static boolean hasPermission(Activity activity) {
        return Build.VERSION.SDK_INT < 36 || activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static void request(Activity activity) {
        activity.requestPermissions(new String[] {PERMISSION}, REQUEST_CODE);
    }
}
