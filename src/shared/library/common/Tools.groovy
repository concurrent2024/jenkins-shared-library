package shared.library.common


class Tools implements Serializable {

    /**
     * 格式化颜色输出
     */
    static def printColor(ctx, value, color = "green") {
        def colors = ['red'  : "\033[31m ${value} \033[0m",
                      'blue' : "\033[34m ${value} \033[0m",
                      'green': "\033[32m ${value} \033[0m"]
        ctx.ansiColor('xterm') {
            ctx.println(colors[color])
        }
    }

    /**
     * 文件内容替换
     */
    static def replaceInFile(ctx, from, to, file) {
        ctx.sh("sed -i -e 's/$from/$to/g' $file")
    }
}