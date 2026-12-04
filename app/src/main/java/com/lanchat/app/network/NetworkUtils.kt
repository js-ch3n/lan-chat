package com.lanchat.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException
import java.net.URI
import java.net.URLEncoder

/** 一个可选的 IPv4 候选地址 */
data class IpCandidate(
    val interfaceName: String,
    val address: String,
    val score: Int,
    val likelyHotspot: Boolean,
)

/**
 * 网络工具：枚举本机 IPv4 地址并识别热点接口；规范化服务器地址。
 * 不假设热点 IP 为 192.168.43.1，不同厂商的接口名与网段都可能不同。
 */
object NetworkUtils {
    const val BIND_ALL = "0.0.0.0"
    const val LOOPBACK_IP = "127.0.0.1"
    const val DEFAULT_PORT = 8080
    const val LEGACY_HOTSPOT_PREFIX = "192.168.43."

    /** 强热点信号：常见的 AP/SoftAP/网桥接口名前缀 */
    private val STRONG_HOTSPOT = Regex(
        "^(ap[0-9]*|softap[0-9_]*|swlan[0-9]+|wlan1|wlan_ap[0-9]*|wifi_ap[0-9_]*|hotspot[0-9_]*|tether[0-9_]*|br[0-9]+|br-.*)$"
    )

    /** 蜂窝数据 / 虚拟 / 点对点接口：其地址对热点客户端不可达，直接排除 */
    private val EXCLUDED = Regex(
        "^(lo|dummy[0-9]*|p2p.*|bt-.*|bnep.*|nap.*|sit[0-9]*|tun[0-9]*|tap[0-9]*|ip6tnl.*|gre.*|rmnet.*|ccmni.*|seth.*|ccemdm.*|pdp.*|wpan.*|vlan-.*)$"
    )

    /** 为某个接口上的 IPv4 地址打分；返回 -1 表示应排除 */
    fun scoreInterface(
        name: String,
        address: String,
        isUp: Boolean = true,
        isLoopback: Boolean = false,
        isPointToPoint: Boolean = false,
    ): Int {
        if (!isUp || isLoopback || isPointToPoint) return -1
        val n = name.lowercase()
        if (EXCLUDED.containsMatchIn(n)) return -1
        if (address.startsWith("169.254.")) return -1 // 链路本地地址不可路由
        var score = 0
        if (STRONG_HOTSPOT.containsMatchIn(n)) score += 100
        score += when {
            address.startsWith(LEGACY_HOTSPOT_PREFIX) -> 60
            address.startsWith("192.168.") -> 30
            address.startsWith("10.") -> 10
            isPrivate172(address) -> 10
            address.startsWith("100.64.") -> 2 // 运营商级 NAT
            else -> 0 // 公网地址（极少见）
        }
        if (n.startsWith("wlan")) score += 20
        if (n.startsWith("eth") || n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm")) score += 5
        return score
    }

    fun isLikelyHotspot(name: String, address: String): Boolean =
        STRONG_HOTSPOT.containsMatchIn(name.lowercase()) || address.startsWith(LEGACY_HOTSPOT_PREFIX)

    private fun isPrivate172(address: String): Boolean {
        if (!address.startsWith("172.")) return false
        val second = address.substringAfter('.').substringBefore('.').toIntOrNull() ?: return false
        return second in 16..31
    }

    /** 枚举所有非 loopback 的 IPv4 地址，按可能性排序 */
    fun enumerateIpv4Addresses(context: Context? = null): List<IpCandidate> {
        val systemIfaces = context?.let { runCatching { systemInterfaceNames(it) }.getOrDefault(emptySet()) } ?: emptySet()
        val result = mutableListOf<IpCandidate>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in interfaces) {
                val name = iface.name ?: continue
                val isUp = iface.isUp
                val isLoop = iface.isLoopback
                val isP2P = iface.isPointToPoint
                val addresses = iface.inetAddresses ?: continue
                for (addr in addresses) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val host = addr.hostAddress ?: continue
                    var score = scoreInterface(name, host, isUp, isLoop, isP2P)
                    if (score < 0) continue
                    if (name in systemIfaces) score += 5
                    result += IpCandidate(name, host, score, isLikelyHotspot(name, host))
                }
            }
        } catch (_: SocketException) {
            // 无权限或枚举失败
        }
        return result.sortedWith(compareByDescending<IpCandidate> { it.score }.thenBy { it.interfaceName }.thenBy { it.address })
    }

    /** 系统已识别的网络接口名（Wi-Fi、以太网、USB 共享等） */
    fun systemInterfaceNames(context: Context): Set<String> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return emptySet()
        val names = mutableSetOf<String>()
        for (network in cm.allNetworks) {
            val lp: LinkProperties? = cm.getLinkProperties(network)
            lp?.interfaceName?.let { names += it }
        }
        return names
    }

    // ---------- 地址规范化 ----------

    private val IPV4_REGEX = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** 是否为合法 IPv4 点分十进制 */
    fun isValidIpv4(ip: String?): Boolean {
        if (ip == null) return false
        val m = IPV4_REGEX.matchEntire(ip) ?: return false
        return m.groupValues.drop(1).all { (it.toIntOrNull() ?: 999) <= 255 }
    }

    /**
     * 把用户输入规范化为 http://host:port 形式。
     * 支持：192.168.43.1、192.168.43.1:8080、http://192.168.43.1:8080/、http://host:8080/index.html
     */
    fun normalizeBaseUrl(input: String, defaultPort: Int = DEFAULT_PORT): String? {
        var s = input.trim()
        if (s.isEmpty()) return null
        val hasScheme = s.startsWith("http://", ignoreCase = true) || s.startsWith("https://", ignoreCase = true)
        // 含其他协议（ws://、ftp:// 等）时拒绝，避免把协议名当作主机名
        if (!hasScheme && s.contains("://")) return null
        if (!hasScheme) s = "http://$s"
        val uri = try {
            URI(s)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        var host = uri.host ?: return null
        if (host.contains(' ')) return null
        // 形如 IPv4 但数值非法（如 999.999.999.999）的地址直接拒绝
        if (IPV4_REGEX.matches(host) && !isValidIpv4(host)) return null
        if (host.startsWith("[") && host.endsWith("]")) host = "[${host.substring(1, host.length - 1)}]"
        val port = if (uri.port == -1) defaultPort else uri.port
        if (port !in 1..65535) return null
        return "$scheme://${host.lowercase()}:$port"
    }

    fun buildUrl(ip: String, port: Int, path: String = "/"): String =
        if (ip.contains(':')) "http://[$ip]:$port$path" else "http://$ip:$port$path"

    fun buildWebSocketUrl(baseUrl: String, token: String, roomId: Long): String {
        val wsBase = if (baseUrl.startsWith("https://", ignoreCase = true)) {
            "wss://" + baseUrl.substring("https://".length)
        } else {
            "ws://" + baseUrl.substringAfter("://")
        }
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        return "$wsBase/ws?token=$encodedToken&roomId=$roomId"
    }

    data class HostPort(val host: String, val port: Int)

    fun parseBaseUrl(baseUrl: String): HostPort? {
        val normalized = normalizeBaseUrl(baseUrl) ?: return null
        val uri = URI(normalized)
        return HostPort(uri.host ?: return null, uri.port)
    }
}
