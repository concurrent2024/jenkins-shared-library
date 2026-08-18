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
                    token: 'generic-build-lib',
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
            NEXUS_PASSWORD = credentials('nexus-sh') // Nexus 仓库 uploader 用户密码
            IS_AUTO_TRIGGER = false // 是否是代码提交自动触发构建
            IS_GEN_QR_CODE = false // 生成二维码 方便手机端扫描
            IS_ARCHIVE = false // 是否归档  多个job会占用磁盘空间
            // KUBECONFIG = credentials('kubernetes-cluster') // k8s集群凭证
            VIKING_ENABLE = "false"
            VIKING_HOST = "api-knowledgebase.mlp.cn-beijing.volces.com"
            VIKING_COLLECTION = "ci_artifacts_lib"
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
                }
            }

            stage('Maven lib构建') {
                when {
                    beforeAgent true
                    expression { return ("${BUILD_TYPE}" == GlobalVars.MavenLib) }
                }
                steps {
                    container('buildkit') {
                        script {
                            sh "cp ./ci/dockerfiles/maven/${CI_DOCKERFILE} ./Dockerfile"
                            def settingsXml = readFile './ci/resources/settings-maven-lib.xml'
                            writeFile file: './settings.xml', text: settingsXml.replaceAll('__PASSWORD__', env.NEXUS_PASSWORD)
                            buildkitBuild()
                        }
                    }
                }
            }

            stage('Npm lib 构建') {
                when {
                    beforeAgent true
                    expression { return ("${BUILD_TYPE}" == GlobalVars.NpmLib) }
                }
                steps {
                    container('buildkit') {
                        script {
                            sh "cp ./ci/dockerfiles/npm/${CI_DOCKERFILE} ./Dockerfile"
                            def npmrcContent = readFile './ci/resources/npmrc-lib'
                            // NEXUS_PASSWORD 使用 Base64 编码后再写入 .npmrc
                            def encodedPassword = env.NEXUS_PASSWORD.bytes.encodeBase64().toString()
                            writeFile file: '.npmrc', text: npmrcContent.replace('__PASSWORD__', encodedPassword)
                            buildkitBuild()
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
                    syncArtifactToViking()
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
    TIMESTAMP = new Date().format("yyyyMMddHHmm")
    DISPLAY_TIMESTAMP = new Date().format("yyyy-MM-dd HH:mm:ss")
    PROJECT_NAME = jsonParams.project_name ? jsonParams.project_name.trim() : ""
    REPO_URL = jsonParams.project_url ? jsonParams.project_url.trim() : ""  
    BRANCH_NAME = jsonParams.branch_name ? jsonParams.branch_name.trim() : ""
    GIT_TAG = jsonParams.commit_tag ? jsonParams.commit_tag.trim() : ""
    BRANCH_NAME_IMAGE_TAG = "lib-${BRANCH_NAME.replaceAll('/', '-')}"
    BUILD_TYPE = jsonParams.build_type ? jsonParams.build_type.trim() : ""
    HELM_PACKAGE = jsonParams.helm_package ? jsonParams.helm_package.trim() : ""
    HELM_PATH = jsonParams.helm_path ? jsonParams.helm_path.trim() : ""
    CI_DOCKERFILE = jsonParams.ci_dockerfile ? jsonParams.ci_dockerfile.trim() : ""
    CI_REGISTRY = "registry.concurrent2024.com"
    CI_IMAGE_BUILD = jsonParams.ci_image_build ? jsonParams.ci_image_build.trim() : ""
    CI_IMAGE_RUNTIME = jsonParams.ci_image_runtime ? jsonParams.ci_image_runtime.trim() : ""
    DINGTALK_ROBOT_NOTICE = jsonParams.dingtalk_robot_notice ? jsonParams.dingtalk_robot_notice.trim() : false
    DINGTALK_ROBOT_TOKEN = jsonParams.dingtalk_robot_token ? jsonParams.dingtalk_robot_token.trim() : ""
    DINGTALK_ROBOT_KEYWORDS = jsonParams.dingtalk_robot_keywords ? jsonParams.dingtalk_robot_keywords.trim() : ""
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
    println "REVISION: ${REVISION}"
    println "REVISION_SHORT: ${REVISION_SHORT}"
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

// buildkit构建
def buildkitBuild() {
    Buildkit.registryAuth(this, CI_REGISTRY, CI_REGISTRY_CREDS_USR, CI_REGISTRY_CREDS_PSW)
    Buildkit.build(
        this, CI_REGISTRY, CI_REGISTRY_CREDS_USR, CI_REGISTRY_CREDS_PSW, PROJECT_NAME, 
        BRANCH_NAME_IMAGE_TAG, REVISION, REVISION_SHORT, CI_IMAGE_BUILD, CI_IMAGE_RUNTIME, TIMESTAMP, 
        false // 不推送到镜像仓库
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
        if ("${currentBuild.result}" == 'SUCCESS') {
            DingTalkRobot.noticeMarkDown(
                this, DINGTALK_ROBOT_TOKEN, DINGTALK_ROBOT_KEYWORDS,
                "构建成功 🎉",
                "## 构建成功 🎉\n" +
                "请查看构建日志 👉 [运行日志](${env.BUILD_URL}console)",
                ""
            )
        } else if ("${currentBuild.result}" == 'ABORTED') {
            DingTalkRobot.noticeMarkDown(
                this, DINGTALK_ROBOT_TOKEN, DINGTALK_ROBOT_KEYWORDS, 
                "构建被取消 🚫",
                "## 构建被取消 🚫\n" +
                "请查看构建日志 👉 [运行日志](${env.BUILD_URL}console)",
                ""
            )
        } else {
            DingTalkRobot.noticeMarkDown(
                this, DINGTALK_ROBOT_TOKEN, DINGTALK_ROBOT_KEYWORDS, 
                "构建失败 💥",
                "## 构建失败 💥\n" +
                "请查看构建日志 👉 [运行日志](${env.BUILD_URL}console)",
                ""
            )
        }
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
        timestamp      : TIMESTAMP,
        buildUrl       : env.BUILD_URL,
        jenkinsJob     : env.JOB_NAME,
        buildNumber    : env.BUILD_NUMBER,
        commitAuthor   : COMMIT_AUTHOR,
        commitMessage  : COMMIT_MESSAGE,
        ciRegistry     : CI_REGISTRY,
        helmPackage    : (binding.hasVariable('HELM_PACKAGE') ? HELM_PACKAGE : "false"),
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
