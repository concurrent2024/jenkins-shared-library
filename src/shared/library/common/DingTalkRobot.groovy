package shared.library.common

import groovy.json.JsonOutput


class DingTalkRobot implements Serializable {

    static def DING_TALK_ROBOT_URL = "https://oapi.dingtalk.com/robot/send?access_token=" // 钉钉通知请求地址
    static def DING_TALK_ROBOT_KEYWORD = ""   // 默认钉钉通知关键字

    /**
     * Markdown类型通知
     * 直接使用http交互更灵活 不再基于封装的插件实现
     * 文档: https://open.dingtalk.com/document/robots/custom-robot-access
     */
    static def noticeMarkDown(ctx, token, keyword, title, content, mobile = "") {
        // 支持多钉钉群同时通知
        def url = "${DING_TALK_ROBOT_URL}${token}"
        println "url: $url"
        if (keyword == null || keyword == "") {
        keyword = DING_TALK_ROBOT_KEYWORD
        }
        println "keyword: $keyword"
        if (mobile != "") { // @通知 内容里必须包含通知的手机号
        content = content + "@" + mobile
        }
        def json = [
                "msgtype" : "markdown",
                "markdown": [
                        "title": "${title}-${keyword}",
                        "text" : "${content}"
                ],
                "at"      : [
                        "atMobiles": [
                                "${mobile}"
                        ],
                        "isAtAll"  : false
                ]
        ]
        println "json: $json"
        def data = HttpRequest.post(ctx, url, JsonOutput.toJson(json))
        ctx.println("钉钉通知结果: ${data}")
    }

    /**
     * ActionCard独立跳转样式类型通知
     */
    static def noticeActionCard(ctx, token, keyword, title, content, btnTitle, btnUrl, mobile = "") {
        // 支持多钉钉群同时通知
        def url = "${DING_TALK_ROBOT_URL}${token}"
        if (keyword == null || keyword == "") {
        keyword = DING_TALK_ROBOT_KEYWORD
        }
        if (mobile != "") { // @通知 内容里必须包含通知的手机号
        content = content + "@" + mobile
        }
        def json = [
                "msgtype"   : "actionCard",
                "actionCard": [
                        "title"         : "${title}-${keyword}",
                        "text"          : "${content}",
                        "btnOrientation": "0",
                        "btns"          : [
                                [
                                        "title"    : btnTitle,
                                        "actionURL": btnUrl
                                ],
                        ]
                ],
                "at"        : [
                        "atMobiles": [
                                "${mobile}"
                        ],
                        "isAtAll"  : false
                ]
        ]
        def data = HttpRequest.post(ctx, url, JsonOutput.toJson(json))
        // ctx.println("钉钉通知结果: ${data}")
    }
}