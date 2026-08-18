#!/usr/bin/env groovy
package shared.library;


class GlobalVars implements Serializable {
    // 在 pipeline 引用方式如下:
    // import shared.library.GlobalVars
    // println GlobalVars.release

    // Build Type
    static String Maven = "maven"
    static String MavenLib = "maven-lib"
    static String NpmWeb = "npm-web"
    static String NpmLib = "npm-lib"
    static String Golang = "golang"
    static String Python = "python"
    static String FlutterWeb = "flutter-web"

}
