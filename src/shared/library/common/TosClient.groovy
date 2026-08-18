package shared.library.common

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.security.MessageDigest
import java.text.SimpleDateFormat

class TosClient implements Serializable {

    static final String SERVICE = "tos"
    static final String ALGORITHM = "TOS4-HMAC-SHA256"

    static def putObject(ctx, String bucket, String endpoint, String region,
                         String objectKey, String content, String contentType,
                         String ak, String sk) {
        def host = "${bucket}.${endpoint}"
        def encodedPath = "/" + encodeObjectKey(objectKey)
        def fullUrl = "https://${host}${encodedPath}"
        byte[] bodyBytes = (content ?: "").getBytes("UTF-8")
        def bodyHash = sha256Hex(bodyBytes)

        def df = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'")
        df.setTimeZone(TimeZone.getTimeZone("UTC"))
        def xDate = df.format(new Date())
        def date = xDate.substring(0, 8)

        def headers = [
            "Host"                : host,
            "X-Tos-Date"          : xDate,
            "X-Tos-Content-Sha256": bodyHash,
            "Content-Type"        : contentType ?: "application/octet-stream",
        ]

        def lowerKeys = headers.keySet().collect { it.toLowerCase() }.sort()
        def canonicalHeaders = lowerKeys.collect { name ->
            def origKey = headers.keySet().find { it.toLowerCase() == name }
            "${name}:${headers[origKey].toString().trim()}"
        }.join("\n") + "\n"
        def signedHeaderList = lowerKeys.join(";")

        def canonicalReq = [
            "PUT",
            encodedPath,
            "",
            canonicalHeaders,
            signedHeaderList,
            bodyHash,
        ].join("\n")

        def credentialScope = "${date}/${region}/${SERVICE}/request"
        def stringToSign = [
            ALGORITHM,
            xDate,
            credentialScope,
            sha256Hex(canonicalReq.getBytes("UTF-8")),
        ].join("\n")

        byte[] kDate = hmacSha256(sk.getBytes("UTF-8"), date)
        byte[] kRegion = hmacSha256(kDate, region)
        byte[] kService = hmacSha256(kRegion, SERVICE)
        byte[] kSigning = hmacSha256(kService, "request")
        def signature = toHex(hmacSha256(kSigning, stringToSign))

        headers["Authorization"] =
            "${ALGORITHM} Credential=${ak}/${credentialScope}, SignedHeaders=${signedHeaderList}, Signature=${signature}"

        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection()
            conn.setRequestMethod("PUT")
            conn.setConnectTimeout(10000)
            conn.setReadTimeout(30000)
            headers.each { k, v ->
                conn.setRequestProperty(k as String, v as String)
            }
            conn.setDoOutput(true)
            OutputStream out = conn.getOutputStream()
            try {
                out.write(bodyBytes)
                out.flush()
            } finally {
                out.close()
            }
            int code = conn.getResponseCode()
            InputStream stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream()
            String body = stream ? stream.getText("UTF-8") : ""
            if (code >= 200 && code < 300) {
                ctx.echo("TOS PUT 成功: ${fullUrl} (code=${code})")
                return [ok: true, code: code, body: body, url: fullUrl]
            }
            def shortBody = body.take(300)
            ctx.echo("TOS PUT 失败: ${fullUrl} (code=${code}) body=${shortBody}")
            return [ok: false, code: code, body: body, url: fullUrl]
        } catch (Exception ex) {
            ctx.echo("TOS PUT 异常: ${fullUrl} 错误=${ex.message}")
            return [ok: false, code: 0, body: ex.message, url: fullUrl]
        }
    }

    static String presignGetUrl(String bucket, String endpoint, String region,
                                String objectKey, String ak, String sk,
                                int expiresSeconds = 3600) {
        def host = "${bucket}.${endpoint}"
        def encodedPath = "/" + encodeObjectKey(objectKey)

        def df = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'")
        df.setTimeZone(TimeZone.getTimeZone("UTC"))
        def xDate = df.format(new Date())
        def date = xDate.substring(0, 8)

        def credentialScope = "${date}/${region}/${SERVICE}/request"
        def credential = "${ak}/${credentialScope}"

        def queryParams = new TreeMap()
        queryParams.put("X-Tos-Algorithm", ALGORITHM)
        queryParams.put("X-Tos-Credential", credential)
        queryParams.put("X-Tos-Date", xDate)
        queryParams.put("X-Tos-Expires", expiresSeconds.toString())
        queryParams.put("X-Tos-SignedHeaders", "host")

        def canonicalQueryParts = []
        queryParams.each { k, v ->
            canonicalQueryParts << "${urlEncode(k.toString())}=${urlEncode(v.toString())}"
        }
        def canonicalQuery = canonicalQueryParts.join("&")

        def canonicalHeaders = "host:${host}\n"
        def signedHeaders = "host"
        def payloadHash = "UNSIGNED-PAYLOAD"

        def canonicalReq = [
            "GET",
            encodedPath,
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash,
        ].join("\n")

        def stringToSign = [
            ALGORITHM,
            xDate,
            credentialScope,
            sha256Hex(canonicalReq.getBytes("UTF-8")),
        ].join("\n")

        byte[] kDate = hmacSha256(sk.getBytes("UTF-8"), date)
        byte[] kRegion = hmacSha256(kDate, region)
        byte[] kService = hmacSha256(kRegion, SERVICE)
        byte[] kSigning = hmacSha256(kService, "request")
        def signature = toHex(hmacSha256(kSigning, stringToSign))

        return "https://${host}${encodedPath}?${canonicalQuery}&X-Tos-Signature=${signature}"
    }

    static String encodeObjectKey(String key) {
        if (!key) {
            return ""
        }
        def parts = []
        key.split("/").each { seg ->
            parts << urlEncode(seg)
        }
        return parts.join("/")
    }

    static String urlEncode(String value) {
        return URLEncoder.encode(value ?: "", "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")
    }

    static String sha256Hex(byte[] data) {
        def md = MessageDigest.getInstance("SHA-256")
        return toHex(md.digest(data))
    }

    static byte[] hmacSha256(byte[] key, String data) {
        def mac = Mac.getInstance("HmacSHA256")
        mac.init(new SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.getBytes("UTF-8"))
    }

    static String toHex(byte[] bytes) {
        def sb = new StringBuilder()
        bytes.each { b ->
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }
}
