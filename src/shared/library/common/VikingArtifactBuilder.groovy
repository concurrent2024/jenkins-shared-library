package shared.library.common

class VikingArtifactBuilder implements Serializable {

    static def sanitizeText(value, int maxLen = 200) {
        def text = (value ?: "").replaceAll("[\\r\\n\\t]+", " ").trim()
        if (text.length() > maxLen) {
            return text.substring(0, maxLen)
        }
        return text
    }

    static def buildPayload(Map params) {
        def projectName    = params.projectName ?: ""
        def branchName     = params.branchName ?: ""
        def branchImageTag = params.branchImageTag ?: branchName
        def timestamp      = params.timestamp ?: ""
        def revisionShort  = params.revisionShort ?: ""
        def ciRegistry     = params.ciRegistry ?: ""

        def imageTag      = "${timestamp}-${revisionShort}-${branchImageTag}"
        def imageRepo     = "${ciRegistry}/concurrent2024/${projectName}"
        def imageFullName = "${imageRepo}:${imageTag}"

        def docInfo = [
            project_name   : projectName,
            branch         : branchName,
            build_type     : params.buildType ?: "",
            result         : params.result ?: "",
            revision       : params.revision ?: "",
            revision_short : revisionShort,
            timestamp      : timestamp,
            build_url      : params.buildUrl ?: "",
            jenkins_job    : params.jenkinsJob ?: "",
            build_number   : params.buildNumber ?: "",
            author         : sanitizeText(params.commitAuthor, 80),
            commit_message : sanitizeText(params.commitMessage, 500),
        ]

        def artifactLine
        if (params.helmPackage == "true") {
            docInfo.putAll([
                artifact_type : "helm_chart",
                chart_name    : params.chartName ?: projectName,
                chart_version : params.chartVersion ?: "",
                chart_repo    : "oci://${ciRegistry}/helm-chart",
            ])
            artifactLine = "Helm Chart: ${docInfo.chart_name}:${docInfo.chart_version} (${docInfo.chart_repo})"
        } else {
            docInfo.putAll([
                artifact_type   : "image",
                image_repo      : imageRepo,
                image_tag       : imageTag,
                image_full_name : imageFullName,
            ])
            artifactLine = "Image: ${imageFullName}"
        }

        def lines = [
            "# 构建产物 ${projectName}",
            "",
            "- 项目: ${projectName}",
            "- 分支: ${branchName}",
            "- 构建类型: ${docInfo.build_type}",
            "- 构建结果: ${docInfo.result}",
            "- 构建时间: ${timestamp}",
            "- Commit: ${revisionShort} (${docInfo.revision})",
            "- 提交者: ${docInfo.author}",
            "- 提交信息: ${docInfo.commit_message}",
            "- ${artifactLine}",
            "- Jenkins Job: ${docInfo.jenkins_job} #${docInfo.build_number}",
            "- 构建链接: ${docInfo.build_url}",
        ]
        def content = lines.join("\n")

        return [content: content, docInfo: docInfo]
    }

}
