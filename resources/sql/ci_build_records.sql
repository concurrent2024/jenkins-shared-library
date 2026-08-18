-- CI 构建记录表：sharedLibraryWeb / sharedLibraryLib 流水线在 post{always} 阶段写入一行
-- 覆盖成功/失败/不稳定/中止，result 列区分；失败构建的镜像/Chart 列通常为 NULL
--
-- 目标数据库：PostgreSQL 16
CREATE TABLE IF NOT EXISTS ci_build_records (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_name    text,
    branch          text,
    build_type      text,
    result          text,
    revision        text,
    revision_short  text,
    build_timestamp text,
    build_url       text,
    jenkins_job     text,
    build_number    integer,
    author          text,
    commit_message  text,
    artifact_type   text,
    image_repo      text,
    image_tag       text,
    image_full_name text,
    chart_name      text,
    chart_version   text,
    chart_repo      text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    -- 幂等保护：同一次构建 (job + build_number) 只保留一行，
    -- post 重启/replay 等重入场景不会重复插入；不同构建 build_number 不同，正常各占一行
    CONSTRAINT uq_ci_build_records_job_build UNIQUE (jenkins_job, build_number)
);

CREATE INDEX IF NOT EXISTS idx_ci_build_records_project_branch
    ON ci_build_records (project_name, branch);

CREATE INDEX IF NOT EXISTS idx_ci_build_records_created_at
    ON ci_build_records (created_at);
