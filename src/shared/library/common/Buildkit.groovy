package shared.library.common

class Buildkit implements Serializable {

    // Docker registry认证
    static def registryAuth(ctx, ciRegistry, ciRegistryCredsUsr, ciRegistryCredsPsw) {
        ctx.sh """
            mkdir -p ~/.docker
            echo '{"auths": {"${ciRegistry}": {"username": "${ciRegistryCredsUsr}", "password": "${ciRegistryCredsPsw}"}}}' > ~/.docker/config.json
        """
        ctx.println("✅ Docker registry 认证完成")
    }

    // 构建镜像
    static def build(
        ctx, ciRegistry, ciRegistryCredsUsr, ciRegistryCredsPsw, projectName, branchName, revision, revisionShort, 
        imageBuild, imageRuntime, timestamp, push=true, extraBuildArgs=[:]
    ) {
        ctx.println("🏗️ 开始构建镜像")
        def image = "${ciRegistry}/concurrent2024/${projectName}:${timestamp}-${revisionShort}-${branchName}"
        def imageCache = [
            "${ciRegistry}/concurrent2024/${projectName}:${branchName}-cache",
            "${ciRegistry}/concurrent2024/${projectName}:cache",
        ]
        
        // 构建固定的 build-arg 参数
        def buildArgs = [
            "--opt build-arg:BRANCH=${branchName}",
            "--opt build-arg:REVISION=${revision}",
            "--opt build-arg:IMAGE_BUILD=${ciRegistry}/${imageBuild}",
            "--opt build-arg:IMAGE_RUNTIME=${ciRegistry}/${imageRuntime}",
        ]
        
        // 添加额外的 build-arg 参数
        extraBuildArgs.each { key, value ->
            buildArgs.add("--opt build-arg:${key}=${value}")
        }
        
        // 将所有 build-arg 参数拼接成字符串
        def buildArgsStr = buildArgs.join(" \\\n                ")
        
        ctx.sh """
            buildctl-daemonless.sh build --local context=. --local dockerfile=. --frontend dockerfile.v0 \
                --opt name=${image} \
                ${buildArgsStr} \
                --import-cache type=registry,ref=${imageCache[0]} \
                --import-cache type=registry,ref=${imageCache[1]} \
                --export-cache type=registry,ref=${imageCache[0]},mode=max,image-manifest=true,oci-mediatypes=true \
                --export-cache type=registry,ref=${imageCache[1]},mode=max,image-manifest=true,oci-mediatypes=true \
                --output type=image,name=${image},push=${push}
        """
        ctx.println("✅ 构建镜像完成")
        ctx.println("🎁 Image Info: ${projectName}:${timestamp}-${revisionShort}-${branchName}")
    }
    
}