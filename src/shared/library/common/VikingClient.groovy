package shared.library.common

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import groovy.json.JsonSlurperClassic

class VikingClient implements Serializable {

    static def addPoint(ctx, host, collection, content, docInfo,
                        ak, sk, region = "cn-north-1", service = "air", retries = 2,
                        Map tosConfig = null) {
        def collectionName = (collection ?: "").trim()
        if (!collectionName.matches('^[A-Za-z][A-Za-z0-9_]*$')) {
            return [
                ok  : false,
                code: 400,
                body: "collection_name 非法: '${collectionName}'，仅支持字母/数字/下划线且首字符必须是字母",
                json: [:]
            ]
        }

        def path = "/api/knowledge/point/add"
        def docId = buildDocId(docInfo)
        def chunkType = (docInfo instanceof Map ? docInfo.chunk_type : null) ?: "text"
        def body = JsonOutput.toJson([
            collection_name: collectionName,
            doc_id         : docId,
            chunk_type     : chunkType,
            content        : content,
            doc_info       : docInfo ?: [:],
        ])
        def url = "https://${host}${path}"
        def lastResponse = [ok: false, code: 0, body: "", json: [:]]
        boolean docCreateAttempted = false

        int attempts = retries + 1
        for (int i = 1; i <= attempts; i++) {
            try {
                def headers = VolcSignerV4.signedHeaders("POST", host, path, null, body, ak, sk, region, service)
                def response = request("POST", url, headers, body)
                lastResponse = response
                if (response.ok) {
                    return response
                }
                Integer apiCode = extractApiCode(response.json)
                if (apiCode == 1001001) {
                    if (!docCreateAttempted && hasTosConfig(tosConfig)) {
                        docCreateAttempted = true
                        ctx.echo("Viking doc 不存在，尝试通过 TOS 自动建 doc：collection=${collectionName}, doc_id=${docId}")
                        def created = ensureDocViaTos(ctx, host, collectionName, docId,
                            content, docInfo, ak, sk, region, service, tosConfig)
                        if (created.ok) {
                            ctx.echo("Viking 首次为 doc_id=${docId} 创建文档（异步切片中），当前构建跳过 point/add，下次构建会写入 point。")
                            return created
                        }
                        ctx.echo("Viking 自动创建 doc 失败(code=${created.code})，本次降级跳过。")
                        break
                    }
                    ctx.echo("Viking doc 不存在: collection=${collectionName}, doc_id=${docId}。请配置 TOS 或在 Viking 控制台预先创建 doc。")
                    break
                }
                if (response.code >= 400 && response.code < 500) {
                    def shortBody = (response.body ?: "").take(500)
                    ctx.echo("Viking 请求失败(code=${response.code})，不再重试，doc_id=${docId}，collection=${collectionName}，body=${shortBody}")
                    break
                }
                def shortBody = (response.body ?: "").take(500)
                ctx.echo("Viking 请求失败(code=${response.code})，第 ${i}/${attempts} 次，body=${shortBody}")
            } catch (Exception ex) {
                ctx.echo("Viking 请求异常，第 ${i}/${attempts} 次: ${ex.message}")
            }
            if (i < attempts) {
                ctx.sleep(time: 2, unit: "SECONDS")
            }
        }
        return lastResponse
    }

    static boolean hasTosConfig(Map tosConfig) {
        if (!tosConfig) {
            return false
        }
        return tosConfig.bucket?.toString()?.trim() &&
               tosConfig.endpoint?.toString()?.trim() &&
               tosConfig.region?.toString()?.trim()
    }

    static def ensureDocViaTos(ctx, String host, String collectionName, String docId,
                               String content, docInfo, String ak, String sk,
                               String region, String service, Map tosConfig) {
        String bucket = tosConfig.bucket.toString().trim()
        String endpoint = tosConfig.endpoint.toString().trim()
        String tosRegion = tosConfig.region.toString().trim()
        String prefix = (tosConfig.prefix ?: "ci-artifacts/").toString()
        prefix = prefix.replaceAll(/^\/+/, "").replaceAll(/\/+$/, "")
        String objectKey = prefix ? "${prefix}/${docId}/seed.md" : "${docId}/seed.md"

        def putResp = TosClient.putObject(ctx, bucket, endpoint, tosRegion,
            objectKey, content ?: "", "text/markdown", ak, sk)
        if (!putResp.ok) {
            return [ok: false, code: putResp.code, body: putResp.body, json: [:]]
        }

        String presigned
        try {
            presigned = TosClient.presignGetUrl(bucket, endpoint, tosRegion, objectKey, ak, sk, 3600)
        } catch (Exception ex) {
            ctx.echo("生成 TOS 预签名 URL 失败: ${ex.message}")
            return [ok: false, code: 0, body: ex.message, json: [:]]
        }

        return addDocFromUrl(ctx, host, collectionName, docId, presigned, "markdown",
            docInfo, ak, sk, region, service)
    }

    static def addDocFromUrl(ctx, String host, String collectionName, String docId,
                             String url, String docType, docInfo,
                             String ak, String sk, String region, String service) {
        def path = "/api/knowledge/doc/add"
        def docName = (docInfo instanceof Map && docInfo.doc_name)
            ? docInfo.doc_name.toString()
            : docId
        def payload = JsonOutput.toJson([
            collection_name: collectionName,
            add_type       : "url",
            doc_id         : docId,
            doc_name       : docName,
            doc_type       : docType ?: "markdown",
            url            : url,
        ])
        def reqUrl = "https://${host}${path}"
        try {
            def headers = VolcSignerV4.signedHeaders("POST", host, path, null, payload, ak, sk, region, service)
            def response = request("POST", reqUrl, headers, payload)
            if (response.ok) {
                ctx.echo("Viking doc/add 成功: doc_id=${docId}")
                return response
            }
            def bodyLower = (response.body ?: "").toLowerCase()
            if (response.code == 409 || bodyLower.contains("already exist")) {
                ctx.echo("Viking doc 已存在: doc_id=${docId}")
                return [ok: true, code: response.code, body: response.body, json: response.json]
            }
            def shortBody = (response.body ?: "").take(500)
            ctx.echo("Viking doc/add 失败: code=${response.code}, body=${shortBody}")
            return response
        } catch (Exception ex) {
            ctx.echo("Viking doc/add 异常: ${ex.message}")
            return [ok: false, code: 0, body: ex.message, json: [:]]
        }
    }

    static Integer extractApiCode(def json) {
        if (!(json instanceof Map)) {
            return null
        }
        def code = json.code
        if (code == null) {
            return null
        }
        try {
            return Integer.parseInt(code.toString())
        } catch (Exception ignored) {
            return null
        }
    }

    static def request(method, requestUrl, headers, body = "") {
        HttpURLConnection conn = (HttpURLConnection) new URL(requestUrl).openConnection()
        conn.setRequestMethod(method)
        conn.setConnectTimeout(10000)
        conn.setReadTimeout(15000)
        headers.each { key, value ->
            conn.setRequestProperty(key as String, value as String)
        }
        if (body) {
            conn.setDoOutput(true)
            OutputStream output = conn.getOutputStream()
            try {
                byte[] payload = body.getBytes("UTF-8")
                output.write(payload)
                output.flush()
            } finally {
                output.close()
            }
        }

        int responseCode = conn.getResponseCode()
        InputStream stream = (responseCode >= 200 && responseCode < 400) ? conn.getInputStream() : conn.getErrorStream()
        String responseBody = stream ? stream.getText("UTF-8") : ""
        def parsed = parseJson(responseBody)

        return [
            ok  : (responseCode >= 200 && responseCode < 300),
            code: responseCode,
            body: responseBody,
            json: parsed
        ]
    }

    static def parseJson(text) {
        if (!text?.trim()) {
            return [:]
        }
        try {
            return new JsonSlurperClassic().parseText(text)
        } catch (Exception ignored) {
            return [raw: text]
        }
    }

    // doc_id 策略：每个项目按年滚动一个 doc，所有构建 point 追加到该 doc 下。
    // 优先级：docInfo.doc_id（显式覆盖） > ci_<project_name>_<year>（按项目名+年份生成）
    static def buildDocId(def docInfo) {
        def map = (docInfo instanceof Map) ? docInfo : [:]
        def explicit = (map.doc_id ?: "").toString().trim()
        if (explicit) {
            return sanitizeDocId(explicit)
        }

        def project = (map.project_name ?: "unknown").toString()
        def year = Calendar.getInstance().get(Calendar.YEAR)
        return sanitizeDocId("ci_${project}_${year}")
    }

    static String sanitizeDocId(String raw) {
        def clean = raw.replaceAll(/[^A-Za-z0-9_]/, "_")
        if (!clean.matches(/^[A-Za-z_].*/)) {
            clean = "ci_${clean}"
        }
        return clean.take(120)
    }
}
