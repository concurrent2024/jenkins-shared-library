package shared.library.common

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest
import java.text.SimpleDateFormat

class VolcSignerV4 implements Serializable {

    static def signedHeaders(String method, String host, String path, Map query,
                             String body, String ak, String sk,
                             String region = "cn-north-1", String service = "air") {
        def df = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'")
        df.setTimeZone(TimeZone.getTimeZone("UTC"))
        def xDate = df.format(new Date())
        def date = xDate.substring(0, 8)

        def bodyBytes = (body ?: "").getBytes("UTF-8")
        def bodyHash = sha256Hex(bodyBytes)

        def headers = [
            "Host"            : host,
            "X-Date"          : xDate,
            "X-Content-Sha256": bodyHash,
            "Content-Type"    : "application/json",
        ]

        def lowerKeys = headers.keySet().collect { it.toLowerCase() }.sort()
        def canonicalHeaders = lowerKeys.collect { name ->
            def origKey = headers.keySet().find { it.toLowerCase() == name }
            "${name}:${headers[origKey].toString().trim()}"
        }.join("\n") + "\n"
        def signedHeaderList = lowerKeys.join(";")

        def canonicalReq = [
            method.toUpperCase(),
            path,
            canonicalQueryString(query),
            canonicalHeaders,
            signedHeaderList,
            bodyHash
        ].join("\n")

        def credentialScope = "${date}/${region}/${service}/request"
        def stringToSign = [
            "HMAC-SHA256",
            xDate,
            credentialScope,
            sha256Hex(canonicalReq.getBytes("UTF-8"))
        ].join("\n")

        def kDate = hmacSha256(sk.getBytes("UTF-8"), date)
        def kRegion = hmacSha256(kDate, region)
        def kService = hmacSha256(kRegion, service)
        def kSigning = hmacSha256(kService, "request")
        def signature = toHex(hmacSha256(kSigning, stringToSign))

        headers["Authorization"] = "HMAC-SHA256 Credential=${ak}/${credentialScope}, SignedHeaders=${signedHeaderList}, Signature=${signature}"
        return headers
    }

    static def canonicalQueryString(Map query) {
        if (!query) {
            return ""
        }
        def keys = query.keySet().sort()
        return keys.collect { k ->
            "${urlEncode(k.toString())}=${urlEncode(query[k]?.toString() ?: "")}"
        }.join("&")
    }

    static def urlEncode(String value) {
        return URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
    }

    static def sha256Hex(byte[] data) {
        def md = MessageDigest.getInstance("SHA-256")
        return toHex(md.digest(data))
    }

    static def hmacSha256(byte[] key, String data) {
        def mac = Mac.getInstance("HmacSHA256")
        mac.init(new SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.getBytes("UTF-8"))
    }

    static def toHex(byte[] bytes) {
        def sb = new StringBuilder()
        bytes.each { b ->
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
