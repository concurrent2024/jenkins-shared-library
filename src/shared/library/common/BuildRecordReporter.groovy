package shared.library.common

// 将本次构建记录写入 PostgreSQL 的可复用编排层。
// 供 sharedLibraryWeb / sharedLibraryLib 等流水线在 post{always} 一行调用：
//   BuildRecordReporter.report(this)
// 连接配置从 ctx.env.PG_* 读取；构建字段从脚本 binding 逐个安全取值，
// 兼容不同流水线的变量差异（缺失即写 SQL NULL），写库失败降级不阻断。
// 字段计算全部自包含，可独立演进。
class BuildRecordReporter implements Serializable {

    // 单行化并截断，避免换行/超长文本影响入库
    private static String sanitize(value, int maxLen) {
        def text = (value ?: "").toString().replaceAll("[\\r\\n\\t]+", " ").trim()
        return text.length() > maxLen ? text.substring(0, maxLen) : text
    }

    static def report(ctx) {
        if (ctx.env.PG_ENABLE != "true") {
            ctx.echo "PG 写入未启用，跳过。"
            return
        }
        if (!ctx.env.PG_HOST?.trim() || !ctx.env.PG_DB?.trim()) {
            ctx.echo "PG host/db 为空，跳过写入。"
            return
        }

        def safe = { String name -> ctx.binding.hasVariable(name) ? ctx.binding.getVariable(name) : null }
        def result = ctx.currentBuild.currentResult
        def author = safe('COMMIT_AUTHOR')
        def commitMessage = safe('COMMIT_MESSAGE')
        // 镜像 tag：web 用 CI_TIMESTAMP，lib 用 TIMESTAMP
        def displayTs = safe('DISPLAY_TIMESTAMP')
        def imageTs = safe('CI_TIMESTAMP') ?: safe('TIMESTAMP')

        def row = [
            project_name   : safe('PROJECT_NAME'),
            branch         : safe('BRANCH_NAME'),
            build_type     : safe('BUILD_TYPE'),
            result         : result,
            revision       : safe('REVISION'),
            revision_short : safe('REVISION_SHORT'),
            build_timestamp: displayTs,
            build_url      : ctx.env.BUILD_URL,
            jenkins_job    : ctx.env.JOB_NAME,
            build_number   : ctx.env.BUILD_NUMBER,
            author         : (author != null ? sanitize(author, 80) : null),
            commit_message : (commitMessage != null ? sanitize(commitMessage, 500) : null),
            artifact_type  : null,
            image_repo     : null,
            image_tag      : null,
            image_full_name: null,
            chart_name     : null,
            chart_version  : null,
            chart_repo     : null,
        ]

        // 关键变量齐全（一般为成功构建）时补全产物字段，失败构建通常保持 NULL，
        // 避免用半截变量拼出不存在的镜像名
        if (safe('PROJECT_NAME') && safe('BRANCH_NAME_IMAGE_TAG') && safe('REVISION_SHORT') && imageTs) {
            try {
                def projectName = safe('PROJECT_NAME')
                def registry    = safe('CI_REGISTRY') ?: ""
                if (safe('HELM_PACKAGE') == "true") {
                    row.artifact_type  = "helm_chart"
                    row.chart_name     = safe('CI_CHART_NAME') ?: projectName
                    row.chart_version  = safe('CI_CHART_VERSION') ?: ""
                    row.chart_repo     = "oci://${registry}/helm-chart"
                } else {
                    def imageTag  = "${imageTs}-${safe('REVISION_SHORT')}-${safe('BRANCH_NAME_IMAGE_TAG')}"
                    def imageRepo = "${registry}/concurrent2024/${projectName}"
                    row.artifact_type   = "image"
                    row.image_repo      = imageRepo
                    row.image_tag       = imageTag
                    row.image_full_name = "${imageRepo}:${imageTag}"
                }
            } catch (Exception ex) {
                ctx.echo "PG 组装产物字段失败(忽略): ${ex.message}"
            }
        }

        try {
            def resp = PostgresClient.insert(
                ctx,
                [
                    host         : ctx.env.PG_HOST,
                    port         : ctx.env.PG_PORT,
                    db           : ctx.env.PG_DB,
                    credentialsId: ctx.env.PG_CREDENTIALS_ID,
                ],
                ctx.env.PG_TABLE,
                row,
                ctx.env.PG_PSQL_CONTAINER
            )
            if (resp.ok) {
                ctx.echo "PG 构建记录写入成功"
            } else {
                def detail = (resp.body ?: "").toString().trim()
                if (detail) {
                    ctx.echo "PG 构建记录写入失败(code=${resp.code})，已降级不阻断构建。详情: ${detail}"
                } else {
                    ctx.echo "PG 构建记录写入失败(code=${resp.code})，已降级不阻断构建"
                }
            }
        } catch (Exception ex) {
            ctx.echo "PG 构建记录写入异常: ${ex.message}，已降级不阻断构建"
        }
    }
}
