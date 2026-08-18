package shared.library.common

// 基于Groovy语言原生HTTP库
class HttpRequest implements Serializable {

    /**
     *  GET请求
     */
    static def get(ctx, requestUrl) {
        def get = new URL(requestUrl).openConnection()
        get.setRequestProperty("Accept", "application/json")
        def responseCode = get.getResponseCode()
        if (responseCode == 200) {
            def content = get.getInputStream().getText()
            //ctx.println("GET获取数据: ${content}")
            return content
        }
    }

    /**
     *  POST请求
     */
    static def post(ctx, requestUrl, jsonBody) {
        // POST请求（带JSON体）
        def post = new URL(requestUrl).openConnection()
        post.setRequestMethod("POST")
        post.setDoOutput(true)
        post.setRequestProperty("Content-Type", "application/json")
        post.getOutputStream().write(jsonBody.getBytes("UTF-8"))
        def responseCode = post.getResponseCode()
        println "responseCode: $responseCode"
        if (responseCode == 200) {
            def content = post.getInputStream().getText()
            ctx.println("POST获取数据: ${content}")
            return content
        }
    }

}

