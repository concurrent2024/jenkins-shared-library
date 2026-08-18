#!groovy
import shared.library.GlobalVars
import shared.library.common.*


def call(Map map) {
    
    // 初始化参数
    getInitParams(map)
    pipeline {
        agent { label "buildkit" }

        triggers {
            // 根据提交代码自动触发CI/CD流水线 在代码库设置WebHooks连接后生效: http://jenkins.domain.com/generic-webhook-trigger/invoke?token=jenkins
            GenericTrigger(
                    genericVariables: [
                            [key: 'JSON_PARAMS', value: '$'],
                    ],
                    token: "testtest",
                    printPostContent: true,
                    silentResponse: false,
            )
        }

        options {
            //失败重试次数
            retry(0)
            //超时时间 job会自动被终止
            timeout(time: 120, unit: 'MINUTES')
            //保持构建的最大个数
            buildDiscarder(logRotator(numToKeepStr: "${map.build_num_keep}", artifactNumToKeepStr: "${map.build_num_keep}"))
            //控制台输出增加时间戳
            timestamps()
            //不允许同一个job同时执行流水线,可被用来防止同时访问共享资源等
            //如果某个stage为unstable状态，则忽略后面的任务，直接退出
            skipStagesAfterUnstable()
            //安静的时期 设置管道的静默时间段（以秒为单位），以覆盖全局默认值
            quietPeriod(1)
            //删除隐式checkout scm语句
            skipDefaultCheckout()
            //日志颜色
            ansiColor('xterm')
            //当agent为Docker或Dockerfile时, 指定在同一个jenkins节点上,每个stage都分别运行在一个新容器中,而不是同一个容器
            //newContainerPerStage()
        }

        environment {
            CI_GIT_CREDENTIALS_ID = "gitlab-rd" // CI仓库信任ID
            GIT_CREDENTIALS_ID = "gitlab-rd" // Git信任ID
            CI_REGISTRY_CREDS = credentials('registry-sh') // CI仓库认证信息
            CI_EXTRA_REGISTRY_CREDS = credentials('harbor-old') 
            IS_AUTO_TRIGGER = false // 是否是代码提交自动触发构建
            IS_GEN_QR_CODE = false // 生成二维码 方便手机端扫描
            IS_ARCHIVE = false // 是否归档  多个job会占用磁盘空间
            // KUBECONFIG = credentials('kubernetes-cluster') // k8s集群凭证
            CI_PUSH_GIT_CREDENTIALS = credentials('gitlab-rd-push-api') // CI Push Api 仓库认证信息
            GO_LIB_GIT_CREDENTIALS = credentials('gitlab-rd') // GO 拉取私有 mod 认证信息
            VIKING_ENABLE = "false"
            VIKING_HOST = "api-knowledgebase.mlp.cn-beijing.volces.com"
            VIKING_COLLECTION = "flops"
            VIKING_REGION = "cn-north-1"
            VIKING_SERVICE = "air"
            VIKING_AK_SK_CREDENTIALS_ID = "volc-devqa-ops"
            VIKING_TOS_BUCKET = "devops-volc-sh-devqa"
            VIKING_TOS_ENDPOINT = "tos-cn-shanghai.volces.com"
            VIKING_TOS_REGION = "cn-shanghai"
            VIKING_TOS_PREFIX = "ci-artifacts/"
            PG_ENABLE = "true" // 构建记录写入 PostgreSQL 开关，配好后改 true
            PG_HOST = "postgres51f7f73ae41b.rds-pg.ivolces.com" // PostgreSQL 主机
            PG_PORT = "5432" // PostgreSQL 端口
            PG_DB = "ci-data" // 目标数据库名
            PG_TABLE = "ci_build_records" // 目标表名
            PG_CREDENTIALS_ID = "ci-postgres" // Jenkins username/password 类型凭证 id
            PG_PSQL_CONTAINER = "postgresql-16" // pod 模板中带 psql 客户端的容器名
        }

        stages {
            
            stage('获取代码') {
                failFast true         //表示其中只要有一个分支构建执行失败，就直接推出不等待其他分支构建
                parallel {  // 并发构建步骤
                    stage('CI代码') {
                        steps {
                            retry(3) {
                                pullCIRepo()
                            }
                        }
                    }
                    stage('项目代码') {
                        steps {
                            retry(3) {
                                pullProjectCode()
                            }
                        }
                    }
                    stage('依赖仓库') {
                        steps {
                            retry(3) {
                                script {
                                    pullDependencyRepos(DEPENDENCIES_REPOS)
                                }
                            }
                        }
                    }
                }
            }

            stage('Maven构建') {
                when {
                    beforeAgent true
                    expression { return ("${BUILD_TYPE}" == GlobalVars.Maven) }
                }
                steps {
                    container('buildkit') {
                        script {
                            sh "cp ./ci/dockerfiles/maven/${CI_DOCKERFILE} ./Dockerfile"
                            sh "cp ./ci/resources/settings-maven.xml ./settings.xml"
                            buildkitBuild()
                        }
                    }
                    container("golang-1-21-1") {
                        script {
                            pushProtobufApi()
                        }
                    }
                }
            }

            stage('npm web 构建') {
                when {
                    beforeAgent true
                    expression { return ("${BUILD_TYPE}" == GlobalVars.NpmWeb) }
                }
                steps {
                    container('buildkit') {
                        script {
                            sh "cp ./ci/dockerfiles/npm/${CI_DOCKERFILE} ./Dockerfile"
                            buildkitBuild()
                        }
                    }
                }
            }

            stage('Go构建') {
                when {
                    beforeAgent true
                    expression { return ("${BUILD_TYPE}" == GlobalVars.Golang) }
                }
                steps {
                    container('buildkit') {
                        script {
                            sh "cp ./ci/dockerfiles/golang/${CI_DOCKERFILE} ./Dockerfile"
                            def netrcContent = readFile './ci/resources/netrc-go'
                            writeFile file: '.netrc', text: netrcContent.replaceAll('__PASSWORD__', env.GO_LIB_GIT_CREDENTIALS_PSW)
                            def gitconfigContent = readFile './ci/resources/gitconfig-go'
                            writeFile file: '.gitconfig', text: gitconfigContent.replaceAll('__PASSWORD__', env.GO_LIB_GIT_CREDENTIALS_PSW)
                            buildkitBuild()
                        }
                    }
                    container("golang-1-21-1") {
                        script {
                            pushProtobufApi()
                        }
                    }
                }
            }
            
            stage('Helm Chart 构建') {
                when {
                    beforeAgent true
                    expression { return ("${HELM_PACKAGE}" == "true") }
                }
                steps {
                    container('helm3') {
                        script {
                            if (!fileExists(HELM_PATH)) {
                                echo "${HELM_PATH} 🚫 helm 目录不存在，跳过 Helm Chart 构建 stage."
                                currentBuild.result = 'UNSTABLE'
                                return
                            }
                            
                            CI_APP_VERSION = BRANCH_NAME
                            if (HELM_NAME != "") {
                                CI_CHART_NAME = HELM_NAME
                            } else {
                                CI_CHART_NAME = PROJECT_NAME
                            }
                            CI_CHART_VERSION="${CI_TIMESTAMP}-${REVISION_SHORT}-${BRANCH_NAME}"
                            
                            sh """
                                echo '${HELM_PATH} 目录存在，🔨开始打包 helm chart.'
                                
                                helm registry login ${CI_REGISTRY} --username 'robot\$ci' --password ${CI_REGISTRY_CREDS_PSW} || \
                                    (echo "🚫 helm registry login 失败." && exit 1)
                                
                                chart_description="${PROJECT_NAME}:${BRANCH_NAME}/${TIMESTAMP}-${REVISION_SHORT}-${BRANCH_NAME}"
                                sed "s~^description: .*~description: \$chart_description~g" ${HELM_PATH}/Chart-template.yaml > ${HELM_PATH}/Chart.yaml
                                sed "s~^  tag: .*~  tag: \"${CI_TIMESTAMP}-${REVISION_SHORT}-${BRANCH_NAME}\"~g" ${HELM_PATH}/values-template.yaml > ${HELM_PATH}/values.yaml
                                
                                helm lint ${HELM_PATH} || (echo "🚫 helm lint 失败." && exit 1)
                                
                                helm package ${HELM_PATH} --version ${CI_CHART_VERSION} --app-version ${CI_APP_VERSION} && echo "✅ helm package 成功." || \
                                    (echo "🚫 helm package 失败." && exit 1)
                                    
                                helm push "${CI_CHART_NAME}-${CI_CHART_VERSION}.tgz" oci://${CI_REGISTRY}/helm-chart && echo "✅ helm push 成功." || \
                                    (echo "🚫 helm push 失败." && exit 1)
                            """
                            // 临时推送到老 harbor 仓库 后续删除（重试5次）
                            if (fileExists("${CI_CHART_NAME}-${CI_CHART_VERSION}.tgz")) {
                                retry(5) {
                                    sh """
                                        sleep 5
                                        helm registry login ${CI_EXTRA_REGISTRY} --username 'robot\$argocd' --password ${CI_EXTRA_REGISTRY_CREDS_PSW} || \
                                        (echo "🚫 helm registry login 失败." && exit 1)
                                        
                                        helm push "${CI_CHART_NAME}-${CI_CHART_VERSION}.tgz" oci://${CI_EXTRA_REGISTRY}/library && echo "✅ helm push 成功." || \
                                        (echo "🚫 helm push 失败." && exit 1)
                                    """
                                }
                            }
                            // 临时推送到 nexus 仓库 后续删除（重试5次）
                            if (fileExists("${CI_CHART_NAME}-${CI_CHART_VERSION}.tgz")) {
                                retry(5) {
                                    sh """
                                        sleep 5
                                        helm repo add local http://nexus.concurrent2024.com/repository/helm
                                        helm nexus-push local "${CI_CHART_NAME}-${CI_CHART_VERSION}.tgz" -u uploader -p uploader && echo "✅ helm nexus-push 成功." || \
                                            (echo "🚫 helm nexus-push 失败." && exit 1)
                                    """
                                }
                            }
                            println("✅ Helm Chart 打包完成")
                            println("🎁 Helm Chart: ${CI_CHART_NAME}-${CI_CHART_VERSION}")
                        }
                    }
                }
            }
        }

        // post包含整个pipeline或者stage阶段完成情况
        post() {
            always {
                script {
                    echo '总是运行，无论成功、失败还是其他状态'
                    BuildRecordReporter.report(this)
                }
            }
            success {
                script {
                    echo '当前成功时运行'
                    currentBuild.result = 'SUCCESS'  // 显式设置构建结果
                    dingNotice()
                }
            }
            failure {
                script {
                    echo '当前失败时才运行'
                    currentBuild.result = 'FAILURE'  // 显式设置构建结果
                    dingNotice()
                }
            }
            unstable {
                script {
                    echo '不稳定状态时运行'
                    currentBuild.result = 'UNSTABLE'  // 显式设置构建结果
                    dingNotice()
                }
            }
            aborted {
                script {
                    echo '被终止时运行'
                    currentBuild.result = 'ABORTED'  // 显式设置构建结果
                    dingNotice()
                }
            }
        }
    }
}

/**
 *  获取初始化参数方法
 */
def getInitParams(map) {
    // JSON_PARAMS为单独项目的初始化参数  JSON_PARAMS为key值  value为json结构  请选择jenkins动态参数中的 "文本参数" 配置  具体参数定义如下
    jsonParams = readJSON text: "${JSON_PARAMS}"
    println "${jsonParams}"
    TIMESTAMP = new Date().format("yyyyMMddHHmmss")
    DISPLAY_TIMESTAMP = new Date().format("yyyy-MM-dd HH:mm:ss")
    RANDOM_SUFFIX = "${String.format("%02d", new Random().nextInt(100))}"
    CI_TIMESTAMP = "${TIMESTAMP.substring(0, 8)}${RANDOM_SUFFIX}"
    PROJECT_NAME = jsonParams.project_name.trim()
    REPO_URL = jsonParams.project_url.trim()  
    BRANCH_NAME = jsonParams.branch_name.trim()
    GIT_TAG = jsonParams.commit_tag.trim()
    BRANCH_NAME_IMAGE_TAG = BRANCH_NAME.replaceAll('/', '-')
    BUILD_TYPE = jsonParams.build_type
    NPM_INSTALL_INTERNAL_LIB = jsonParams.npm_install_internal_lib
    def depsRaw = jsonParams.get('dependencies_repos')
    if (depsRaw instanceof String && depsRaw.trim()) {
        DEPENDENCIES_REPOS = readJSON(text: depsRaw)
    } else if (depsRaw instanceof List) {
        DEPENDENCIES_REPOS = depsRaw
    } else {
        DEPENDENCIES_REPOS = []
    }
    EXTRA_BUILD_ARGS = [:]
    HELM_PACKAGE = jsonParams.helm_package
    HELM_PATH = jsonParams.helm_path.trim()
    HELM_NAME = jsonParams.helm_name.trim()
    UNIT_TEST = jsonParams.unit_test
    CI_DOCKERFILE = jsonParams.ci_dockerfile.trim()
    CI_REGISTRY = "registry.concurrent2024.com"
    CI_EXTRA_REGISTRY = "harbor.concurrent2024.com"
    CI_IMAGE_BUILD = jsonParams.ci_image_build.trim()
    CI_IMAGE_RUNTIME = jsonParams.ci_image_runtime.trim()
    DINGTALK_ROBOT_NOTICE = jsonParams.dingtalk_robot_notice
    DINGTALK_ROBOT_TOKEN = jsonParams.dingtalk_robot_token.trim()
    DINGTALK_ROBOT_KEYWORDS = jsonParams.dingtalk_robot_keywords.trim()

    // 是否推送 protobuf api
    PUSH_API = jsonParams.push_api

    if (NPM_INSTALL_INTERNAL_LIB == "true") {
        EXTRA_BUILD_ARGS = [
            "NPM_INSTALL_INTERNAL_LIB": "true"
        ]
    }
}

/**
 * 获取项目代码
 */
def pullProjectCode() {
    println "GIT_TAG: ${GIT_TAG}"
    if ("${GIT_TAG}" == "") { // 基于分支最新代码构建
        println "Git构建分支是: ${BRANCH_NAME} 📇"
        // 仓库地址是否包含.git后缀 没有添加
        if (!"${REPO_URL}".contains(".git")) {
            REPO_URL = "${REPO_URL}.git"
        }
        // sh "git --version"  // 建议使用git 2.0以上的高级版本  否则可能有兼容性问题
        // sh "which git"
        // https仓库下载报错处理 The certificate issuer's certificate has expired.  Check your system date and time.
        sh "git config --global http.sslVerify false || true"
        // def git = git url: "${REPO_URL}", branch: "${BRANCH_NAME}", credentialsId: "${GIT_CREDENTIALS_ID}"
        // println "${git}"
        println "branch: ${BRANCH_NAME}"
        println "repo_url: ${REPO_URL}"
        println "git_credentials_id: ${GIT_CREDENTIALS_ID}"
        // 在node节点工具位置选项配置 which git的路径 才能拉取代码!!!
        // 对于大体积仓库或网络不好情况 自定义代码下载超时时间
        checkout([$class           : 'GitSCM', // 其它代码版本工具 MercurialSCM、SubversionSCM
                  branches         : [[name: "*/${BRANCH_NAME}"]],
                  extensions       : [[$class: 'CloneOption', timeout: 30]],
                  gitTool          : 'Default',
                  userRemoteConfigs: [[credentialsId: "${GIT_CREDENTIALS_ID}", url: "${REPO_URL}"]]
        ])
    } else {  // 基于Git标签代码构建
        println "Git构建标签是: ${GIT_TAG} 📇"
        checkout([$class                           : 'GitSCM',
                  branches                         : [[name: "${GIT_TAG}"]],
                  doGenerateSubmoduleConfigurations: false,
                  extensions                       : [[$class: 'CloneOption', timeout: 30]],
                  gitTool                          : 'Default',
                  submoduleCfg                     : [],
                  userRemoteConfigs                : [[credentialsId: "${GIT_CREDENTIALS_ID}", url: "${REPO_URL}"]]
        ])
    }

    // 是否存在CI代码
    dir("${env.WORKSPACE}/ci") {
        existCiCode()
    }

    // 获取当前代码的commit id
    REVISION = sh(returnStdout: true, script: 'git rev-parse HEAD').trim()
    REVISION_SHORT = REVISION.substring(0, 7)
    COMMIT_AUTHOR = sh(returnStdout: true, script: 'git log -1 --pretty=%an').trim()
    COMMIT_MESSAGE = sh(returnStdout: true, script: 'git log -1 --pretty=%B').trim()
    IMAGE_TAG = "${CI_TIMESTAMP}-${REVISION_SHORT}-${BRANCH_NAME_IMAGE_TAG}"
    IMAGE_FULL_NAME = "${PROJECT_NAME}:${IMAGE_TAG}"
    println "REVISION: ${REVISION}"
    println "REVISION_SHORT: ${REVISION_SHORT}"
    println "COMMIT_AUTHOR: ${COMMIT_AUTHOR}"
    println "COMMIT_MESSAGE: ${COMMIT_MESSAGE}"
    println "IMAGE_TAG: ${IMAGE_TAG}"
    println "IMAGE_FULL_NAME: ${IMAGE_FULL_NAME}"
}

/**
 * 获取CI代码库
 */
def pullCIRepo() {
    // 同步部署脚本和配置文件等
    dir("${env.WORKSPACE}/ci") {
        ciRepoUrl = scm.userRemoteConfigs[0].url
        ciRepoBranchName = scm.branches[0].name
        // 根据jenkins配置的scm分支 获取相应分支下脚本和配置 支持多分支构建
        println "ci repo url: ${ciRepoUrl}"
        println "ci repo branch name: ${ciRepoBranchName}"
        // 拉取Git上的部署文件 无需人工上传
        git url: "${ciRepoUrl}", 
            branch: "${ciRepoBranchName}",
            changelog: false,
            credentialsId: "${CI_GIT_CREDENTIALS_ID}"
    }
}

/**
 * 拉取依赖仓库
 * 参考 pullCIRepo 方法，可根据需要拉取多个依赖仓库
 *
 * @param repos 依赖仓库列表，每个元素包含 url、branch 等信息
 * 例如:
 * [
 *   [url: "https://github.com/org/dependency1.git", branch: "main"],
 *   [url: "https://github.com/org/dependency2.git", branch: "release"]
 * ]
 */
def pullDependencyRepos(repos) {
    if (repos && repos instanceof List) {
        repos.each { repo ->
            def depUrl = repo.url
            def depBranch = repo.branch ?: "main"
            def depDir = repo.dir ?: depUrl?.tokenize('/').last()?.replace('.git','')

            println "拉取依赖仓库: ${depUrl}，分支: ${depBranch}，目录: ${depDir}"
            dir("${env.WORKSPACE}/dependenciesRepos/${depDir}") {
                git url: "${depUrl}",
                    branch: "${depBranch}",
                    changelog: false,
                    credentialsId: "${CI_GIT_CREDENTIALS_ID}"
            }
        }
    } else {
        println "未配置依赖仓库列表或格式非法"
    }
}



// buildkit构建
def buildkitBuild() {
    Buildkit.registryAuth(this, CI_REGISTRY, CI_REGISTRY_CREDS_USR, CI_REGISTRY_CREDS_PSW)
    Buildkit.build(
        this, CI_REGISTRY, CI_REGISTRY_CREDS_USR, CI_REGISTRY_CREDS_PSW, PROJECT_NAME, BRANCH_NAME_IMAGE_TAG, 
        REVISION, REVISION_SHORT, CI_IMAGE_BUILD, CI_IMAGE_RUNTIME, CI_TIMESTAMP, true, EXTRA_BUILD_ARGS
    )
}


// 是否存在CI代码
def existCiCode() {
    if (!fileExists(".ci")) {
        // "为保证先后顺序拉取代码 可能导致第一次构建时候无法找到CI仓库代码 重新拉取代码"
        pullCIRepo()
    }
}


def dingNotice() {
    if ("${DINGTALK_ROBOT_NOTICE}" == 'true') {
        // 构建状态信息
        def statusEmoji = ""
        def statusText = ""
        
        if ("${currentBuild.result}" == 'SUCCESS') {
            statusEmoji = "✅"
            statusText = "构建成功"
        } else if ("${currentBuild.result}" == 'ABORTED') {
            statusEmoji = "🚫"
            statusText = "构建被取消"
        } else if ("${currentBuild.result}" == 'UNSTABLE') {
            statusEmoji = "⚠️"
            statusText = "构建不稳定"
        } else {
            statusEmoji = "❌"
            statusText = "构建失败"
        }
        
        // 构建 Markdown 内容
        def content = new StringBuilder()
        content.append("### ${statusEmoji} ${statusText}\n\n")
        content.append("---\n\n")
        content.append("**项目: `${PROJECT_NAME}`**\n\n")
        content.append("分支: `${BRANCH_NAME}`\n\n")
        content.append("作者: `${COMMIT_AUTHOR}`\n\n")
        content.append("提交信息: `${COMMIT_MESSAGE}`\n\n")
        content.append("Commit ID: `${REVISION_SHORT}`\n\n")
        
        // 镜像和 Chart 信息（构建成功时显示）
        if ("${currentBuild.result}" == 'SUCCESS') {
            content.append("---\n\n")
            // Helm Chart 信息（如果存在）
            if (HELM_PACKAGE == "true") {
                def chartName = "${PROJECT_NAME}"
                def chartFullPath = "oci://${CI_REGISTRY}/helm-chart/${PROJECT_NAME}:${CI_CHART_VERSION}"
                content.append("**📋 Helm Chart**\n\n")
                content.append("```\n")
                content.append("${chartName}:\n")
                content.append("${CI_CHART_VERSION}\n")
                content.append("```\n\n")
            } else {
                content.append("**📦 镜像信息**\n\n")
                content.append("```\n")
                content.append("${IMAGE_FULL_NAME}\n")
                content.append("```\n\n")
            }
        }
        
        content.append("---\n\n")
        content.append("📝 [查看构建状态](${env.BUILD_URL})\n")
        
        DingTalkRobot.noticeMarkDown(
            this, DINGTALK_ROBOT_TOKEN, DINGTALK_ROBOT_KEYWORDS,
            "${statusText} - ${PROJECT_NAME}",
            content.toString(),
            ""
        )
    }
}

def syncArtifactToViking() {
    if ("${VIKING_ENABLE}" != "true") {
        echo "Viking 入库未启用，跳过。"
        return
    }
    if (!VIKING_HOST?.trim() || !VIKING_COLLECTION?.trim()) {
        echo "Viking host/collection 为空，跳过入库。"
        return
    }

    def parts = VikingArtifactBuilder.buildPayload([
        projectName    : PROJECT_NAME,
        branchName     : BRANCH_NAME,
        branchImageTag : BRANCH_NAME_IMAGE_TAG,
        buildType      : BUILD_TYPE,
        result         : "${currentBuild.result}",
        revision       : REVISION,
        revisionShort  : REVISION_SHORT,
        timestamp      : DISPLAY_TIMESTAMP,
        buildUrl       : env.BUILD_URL,
        jenkinsJob     : env.JOB_NAME,
        buildNumber    : env.BUILD_NUMBER,
        commitAuthor   : COMMIT_AUTHOR,
        commitMessage  : COMMIT_MESSAGE,
        imageFullName  : IMAGE_FULL_NAME,
        helmPackage    : HELM_PACKAGE,
        chartName      : (binding.hasVariable('CI_CHART_NAME') ? CI_CHART_NAME : null),
        chartVersion   : (binding.hasVariable('CI_CHART_VERSION') ? CI_CHART_VERSION : null),
    ])

    def overrideDocId = (env.VIKING_DOC_ID ?: "").trim()
    if (overrideDocId) {
        parts.docInfo.doc_id = overrideDocId
    }

    def tosConfig = [
        bucket  : env.VIKING_TOS_BUCKET,
        endpoint: env.VIKING_TOS_ENDPOINT,
        region  : env.VIKING_TOS_REGION,
        prefix  : env.VIKING_TOS_PREFIX,
    ]

    try {
        withCredentials([usernamePassword(
            credentialsId: "${VIKING_AK_SK_CREDENTIALS_ID}",
            usernameVariable: "VIKING_AK",
            passwordVariable: "VIKING_SK"
        )]) {
            def response = VikingClient.addPoint(
                this, VIKING_HOST, VIKING_COLLECTION,
                parts.content, parts.docInfo,
                env.VIKING_AK, env.VIKING_SK,
                VIKING_REGION, VIKING_SERVICE, 2,
                tosConfig
            )
            if (response.ok) {
                echo "Viking 入库成功"
            } else {
                echo "Viking 入库失败(code=${response.code})，已降级不阻断构建"
            }
        }
    } catch (Exception ex) {
        echo "Viking 入库异常: ${ex.message}，已降级不阻断构建"
    }
}

def pushProtobufApi() {
    if ("${PUSH_API}" == 'true') {
        def pushFile = env.CI_PUSH_FILE ?: "push-job.sh"
        if (!fileExists(pushFile)) {
            error "❌ PUSH_API 为 ${PUSH_API}, 但推送 API 文件 '${pushFile}' 不存在。"
        }
        sh "go version"
        withEnv([
            "CI_PUSH_EMAIL=jenkins@concurrent2024.com",
            "CI_PUSH_FILE=push-job.sh",
            "CI_PUSH_BRANCH=${BRANCH_NAME}",
            "CI_PUSH_PROJECT=${PROJECT_NAME}",
            "CI_PUSH_USER=${CI_PUSH_GIT_CREDENTIALS_USR}",
            "CI_PUSH_PASSWORD=${CI_PUSH_GIT_CREDENTIALS_PSW}",
        ]) {
            sh "/bin/bash ./$CI_PUSH_FILE"
        }
    } else {
        println"PUSH_API is ${PUSH_API}, skip pushing protobuf api"
    }
}
