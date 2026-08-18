package shared.library.common

class PostgresClient implements Serializable {

    // 将 row 以安全方式 INSERT 到 table。
    // conn: [host, port, db, credentialsId]
    // row : 列名 -> 值（值为 null 时写入 SQL NULL）
    // container: pod 模板中带 psql 客户端的容器名
    //
    // 安全性：非 null 值通过 withEnv 注入环境变量，再用 psql 的 -v 传入并以 :'var'
    // 客户端引用，避免 SQL 注入与引号转义问题；值本身不参与 shell/SQL 拼接。
    // 注意：:'var' 在 psql -c 下常不展开（会原样发给服务端导致 syntax error near ":"），
    // 必须把 SQL 写成文件后用 -f 执行。
    //
    // 防挂死：psql 默认会交互式等待密码、且连接无超时，任一情况都会无限阻塞 post 阶段。
    // 故 -w 禁止密码提示、PGCONNECT_TIMEOUT/statement_timeout 限制连接与语句耗时，
    // 外层再套 Jenkins timeout 兜底，确保写库最多耗时 TIMEOUT_SECONDS。
    //
    // 注意：Jenkins durable-task 在 container 内 sh 启动失败时 returnStatus 常为 -2，
    // 并打印 "process apparently never started"；这与本脚本 exit 2（凭证为空）不同。
    static final int CONNECT_TIMEOUT_SECONDS = 10
    static final int STATEMENT_TIMEOUT_MS = 15000
    static final int TIMEOUT_SECONDS = 60

    static def insert(ctx, Map conn, String table, Map row, String container) {
        def cols = row.keySet().toList()

        def envVars = [
            "PGCONNECT_TIMEOUT=${CONNECT_TIMEOUT_SECONDS}",
            "PGOPTIONS=-c statement_timeout=${STATEMENT_TIMEOUT_MS}",
        ]
        def vArgsList = []
        def valueExprs = []

        cols.eachWithIndex { col, idx ->
            def val = row[col]
            if (val == null) {
                valueExprs.add("NULL")
            } else {
                def varName = "v${idx}"
                def envName = "PG_VAL_${idx}"
                envVars.add("${envName}=${val.toString()}")
                // 使用 --set= 形式，避免 shell 分词问题
                vArgsList.add("--set=${varName}=\"\$${envName}\"")
                valueExprs.add(":'${varName}'")
            }
        }

        def colList = cols.join(", ")
        def valList = valueExprs.join(", ")
        def sql = "INSERT INTO ${table} (${colList}) VALUES (${valList}) " +
                  "ON CONFLICT (jenkins_job, build_number) DO NOTHING;\n"
        def vArgs = vArgsList.join(" ")
        def sqlFile = ".pg-insert.sql"
        def outFile = ".pg-insert-out.txt"

        def result = [ok: false, code: -1, body: ""]
        try {
            // 由 jnlp/当前上下文写 SQL 文件（属主一般为 1000），容器内只读执行
            ctx.writeFile file: sqlFile, text: sql
            ctx.echo "PG 写库开始：container=${container}, host=${conn.host}, db=${conn.db}, credentialsId=${conn.credentialsId}"
            ctx.timeout(time: TIMEOUT_SECONDS, unit: "SECONDS") {
                ctx.container(container) {
                    ctx.withEnv(envVars) {
                        ctx.withCredentials([ctx.usernamePassword(
                            credentialsId  : conn.credentialsId,
                            usernameVariable: "PG_USER",
                            passwordVariable: "PGPASSWORD"
                        )]) {
                            def status = ctx.sh(
                                returnStatus: true,
                                script: """
                                    set +x
                                    if [ -z "\$PGPASSWORD" ]; then
                                        echo "PGPASSWORD 为空，凭证未注入（检查 ${conn.credentialsId} 是否为 Username with password 类型）"
                                        exit 2
                                    fi
                                    set +e
                                    # 必须用 -f：psql 的 :'var' 在 -c 下不会展开，会原样发给服务端
                                    psql -w -X --set ON_ERROR_STOP=1 \\
                                        -h '${conn.host}' -p '${conn.port}' -U "\$PG_USER" -d '${conn.db}' \\
                                        ${vArgs} \\
                                        -f "${sqlFile}" > "${outFile}" 2>&1
                                    status=\$?
                                    cat "${outFile}"
                                    exit \$status
                                """
                            )

                            // Jenkins durable-task：进程未启动时常返回 -2（不是本脚本 exit 2）
                            if (status == -2) {
                                result = [
                                    ok  : false,
                                    code: -2,
                                    body: "container('${container}') 内 sh 未能启动 (process apparently never started)。常见原因：sidecar 与 jnlp uid 不一致，无法写入属主 1000 的 @tmp。"
                                ]
                            } else {
                                def body = ""
                                // 成功时无需回读 psql 输出；失败时才读取详情供上层日志使用
                                if (status != 0) {
                                    try {
                                        if (ctx.fileExists(outFile)) {
                                            body = (ctx.readFile(outFile) ?: "").toString().take(1000)
                                        }
                                    } catch (Exception ignored) {
                                        body = ""
                                    }
                                }
                                if (status == 2 && !body) {
                                    body = "可能是 PGPASSWORD 未注入（脚本 exit 2）"
                                }
                                result = [ok: (status == 0), code: status, body: body]
                            }
                        }
                    }
                }
            }
        } catch (Exception ex) {
            result = [ok: false, code: -1, body: ex.message]
        }
        return result
    }
}
