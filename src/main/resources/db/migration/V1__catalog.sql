-- finance_control only. These are local demonstration catalog snapshots, not
-- customer production releases. No customer trace, bind value or business row
-- is copied into this migration.

create table finance_catalog_release (
    release_id varchar(96) primary key,
    release_version varchar(32) not null,
    mode varchar(32) not null check (mode = 'local-mock'),
    origin varchar(32) not null check (origin = 'LOCAL_DEMO'),
    status varchar(16) not null check (status in ('DRAFT', 'PUBLISHED')),
    summary text not null,
    published_at timestamptz,
    manifest_json jsonb not null default '{}'::jsonb,
    manifest_sha256 varchar(64),
    check (status <> 'PUBLISHED' or (published_at is not null
        and manifest_sha256 ~ '^[0-9a-f]{64}$'))
);

create table finance_catalog_template (
    release_id varchar(96) not null references finance_catalog_release(release_id),
    template_key varchar(96) not null,
    template_version varchar(32) not null,
    execution_scope varchar(32) not null check (execution_scope = 'LOCAL_MOCK_ONLY'),
    primary key (release_id, template_key)
);

create table finance_catalog_evidence (
    release_id varchar(96) not null,
    evidence_id varchar(96) not null,
    template_key varchar(96) not null,
    origin varchar(32) not null check (origin in (
        'STATIC_DEFINITION', 'APP_OBSERVATION', 'LOCAL_SIMULATION', 'PROJECT_DESIGN')),
    verification_status varchar(64) not null check (verification_status in (
        'STATIC_ONLY', 'OBSERVED_SINGLE_REQUEST', 'LOCAL_DEMO_NOT_CUSTOMER_VALIDATED',
        'DESIGN_REFERENCE', 'PENDING')),
    visibility varchar(32) not null check (visibility in ('PUBLISHED_REDACTED', 'GOVERNANCE_ONLY')),
    redacted boolean not null default true check (redacted),
    scope text not null,
    locator text not null,
    source_sha256 varchar(64) check (source_sha256 is null or source_sha256 ~ '^[0-9a-f]{64}$'),
    summary text not null,
    limitations text[] not null default array[]::text[],
    evidence_order integer not null default 0,
    primary key (release_id, evidence_id),
    foreign key (release_id, template_key)
        references finance_catalog_template(release_id, template_key),
    check (verification_status <> 'PENDING' or visibility = 'GOVERNANCE_ONLY')
);

create table finance_catalog_active (
    singleton boolean primary key default true check (singleton),
    release_id varchar(96) not null references finance_catalog_release(release_id)
);

create function finance_catalog_guard_child() returns trigger
language plpgsql as $$
declare
    target_release varchar(96);
    release_status varchar(16);
begin
    if tg_op = 'UPDATE' and old.release_id <> new.release_id then
        raise exception using errcode = '55000', message = 'Catalog version identity is immutable';
    end if;
    if tg_op = 'DELETE' then
        target_release := old.release_id;
    else
        target_release := new.release_id;
    end if;
    -- A publishing update serializes against draft child writes on this row.
    select status into release_status from finance_catalog_release
        where release_id = target_release for share;
    if release_status is distinct from 'DRAFT' then
        raise exception using errcode = '55000', message = 'Published catalog snapshots cannot be changed';
    end if;
    if tg_op = 'DELETE' then return old; end if;
    return new;
end;
$$;

create trigger finance_catalog_template_immutable
    before insert or update or delete on finance_catalog_template
    for each row execute function finance_catalog_guard_child();
create trigger finance_catalog_evidence_immutable
    before insert or update or delete on finance_catalog_evidence
    for each row execute function finance_catalog_guard_child();

create function finance_catalog_guard_release() returns trigger
language plpgsql as $$
declare
    template_manifest jsonb;
begin
    if tg_op = 'INSERT' then
        if new.status <> 'DRAFT' then
            raise exception using errcode = '55000', message = 'A release must start as a draft';
        end if;
        return new;
    end if;
    if old.status = 'PUBLISHED' then
        raise exception using errcode = '55000', message = 'Published release records are immutable';
    end if;
    if tg_op = 'DELETE' then return old; end if;
    if old.release_id <> new.release_id then
        raise exception using errcode = '55000', message = 'Catalog version identity is immutable';
    end if;
    if new.status = 'PUBLISHED' then
        if not exists (select 1 from finance_catalog_template where release_id = new.release_id) then
            raise exception using errcode = '55000', message = 'A release requires at least one template';
        end if;
        if exists (
            select 1 from finance_catalog_template t
             where t.release_id = new.release_id and not exists (
                select 1 from finance_catalog_evidence e
                 where e.release_id = t.release_id and e.template_key = t.template_key
                   and e.visibility = 'PUBLISHED_REDACTED' and e.redacted
                   and e.verification_status <> 'PENDING')) then
            raise exception using errcode = '55000', message = 'A template requires published redacted evidence';
        end if;
        select jsonb_agg(jsonb_build_object(
            'templateKey', t.template_key,
            'templateVersion', t.template_version,
            'executionScope', t.execution_scope,
            'evidence', coalesce((
                select jsonb_agg(jsonb_build_object(
                    'id', e.evidence_id, 'origin', e.origin,
                    'verificationStatus', e.verification_status, 'scope', e.scope,
                    'locator', e.locator, 'sourceSha256', e.source_sha256,
                    'summary', e.summary, 'limitations', e.limitations)
                    order by e.evidence_order, e.evidence_id)
                  from finance_catalog_evidence e
                 where e.release_id = t.release_id and e.template_key = t.template_key
                   and e.visibility = 'PUBLISHED_REDACTED' and e.redacted
                   and e.verification_status <> 'PENDING'), '[]'::jsonb))
            order by t.template_key)
          into template_manifest from finance_catalog_template t where t.release_id = new.release_id;
        new.manifest_json := jsonb_build_object('releaseId', new.release_id,
            'releaseVersion', new.release_version, 'mode', new.mode, 'origin', new.origin,
            'summary', new.summary, 'templates', template_manifest);
        new.manifest_sha256 := encode(sha256(convert_to(new.manifest_json::text, 'UTF8')), 'hex');
        if new.published_at is null then new.published_at := clock_timestamp(); end if;
    end if;
    return new;
end;
$$;

create trigger finance_catalog_release_immutable
    before insert or update or delete on finance_catalog_release
    for each row execute function finance_catalog_guard_release();

create function finance_catalog_guard_active() returns trigger
language plpgsql as $$
declare
    release_status varchar(16);
begin
    select status into release_status from finance_catalog_release
        where release_id = new.release_id for share;
    if release_status is distinct from 'PUBLISHED' then
        raise exception using errcode = '55000', message = 'Active catalog must reference a published release';
    end if;
    return new;
end;
$$;

create trigger finance_catalog_active_published
    before insert or update on finance_catalog_active
    for each row execute function finance_catalog_guard_active();

-- Both historical and active versions are explicitly seeded local snapshots.
insert into finance_catalog_release
    (release_id, release_version, mode, origin, status, summary)
values
    ('rel-local-asset-v0', '0.9.0', 'local-mock', 'LOCAL_DEMO', 'DRAFT',
     '本地预置历史快照，仅用于版本追溯演示，不是客户发布或验收记录。'),
    ('rel-local-asset-v1', '1.0.0', 'local-mock', 'LOCAL_DEMO', 'DRAFT',
     '本地初版目录：静态记录、应用观察与合成执行分开；未完成客户生产接入或金额对账。'),
    ('rel-local-asset-draft', 'next-draft', 'local-mock', 'LOCAL_DEMO', 'DRAFT',
     '待核结构材料示例，不是活动版本，不进入前台可执行目录。');

insert into finance_catalog_template
    (release_id, template_key, template_version, execution_scope)
values
    ('rel-local-asset-v0', 'asset-card-original-value', '0.9.0', 'LOCAL_MOCK_ONLY'),
    ('rel-local-asset-v1', 'asset-card-original-value', '1.0.0', 'LOCAL_MOCK_ONLY'),
    ('rel-local-asset-draft', 'asset-card-original-value', 'next-draft', 'LOCAL_MOCK_ONLY');

insert into finance_catalog_evidence
    (release_id, evidence_id, template_key, origin, verification_status, visibility,
     scope, locator, source_sha256, summary, limitations, evidence_order)
values
    ('rel-local-asset-v0', 'ev-local-seed-v0', 'asset-card-original-value',
     'LOCAL_SIMULATION', 'LOCAL_DEMO_NOT_CUSTOMER_VALIDATED', 'PUBLISHED_REDACTED',
     '历史目录快照；finance_mock 独立合成口径。',
     'apps/finance-query-backend/db/init.sql — finance_mock 合成样例', null,
     '预置的本地历史模板版本；不表示曾在客户环境执行。',
     array['仅用于目录版本追溯。', '不是客户历史执行记录或客户金额。'], 10),
    ('rel-local-asset-v1', 'ev-static-asset-form', 'asset-card-original-value',
     'STATIC_DEFINITION', 'STATIC_ONLY', 'PUBLISHED_REDACTED',
     '既有脱敏核验报告记录的表单与 BE 逻辑映射。',
     'outputs/asset-lineage-20261110/资产卡片数据字典到业务逻辑核验.md:23',
     '1a551b63b34e82cfffa8db5892318dc9b63f7a677c7e953fe64710fcc7bf420c',
     '资产原值控件对应 GDZCZY_ZCYZ；BE 记录 Decimal、Length 20、Precision 8。',
     array['静态定义不证明该次运行命中。', 'BE 类型不等于物理列类型或页面显示精度。', '原 ZIP 本轮未重新核验。'], 10),
    ('rel-local-asset-v1', 'ev-app-initial-2025', 'asset-card-original-value',
     'APP_OBSERVATION', 'OBSERVED_SINGLE_REQUEST', 'PUBLISHED_REDACTED',
     '2025 年度物理对象；一次离线应用调用链观察，不是新采集流量。',
     'outputs/asset-lineage-20261110/资产卡片数据字典到业务逻辑核验.md:39（既有脱敏定位 [26]）',
     '1a551b63b34e82cfffa8db5892318dc9b63f7a677c7e953fe64710fcc7bf420c',
     '报告记录资产主表初填任务结果的 ZCYZ、LJZJ、JZZB；所属与使用部门角色独立。',
     array['不复制原客户 Trace、任务标识或绑定值。', '不能据一次调用链推断完整物理 ER 或全部执行分支。'], 20),
    ('rel-local-asset-v1', 'ev-app-period-2025', 'asset-card-original-value',
     'APP_OBSERVATION', 'OBSERVED_SINGLE_REQUEST', 'PUBLISHED_REDACTED',
     '2025 年度一次应用观察的期间覆盖条件。',
     'outputs/asset-lineage-20261110/资产卡片数据字典到业务逻辑核验.md:40（既有脱敏定位 [41]/[83]/[100]）',
     '1a551b63b34e82cfffa8db5892318dc9b63f7a677c7e953fe64710fcc7bf420c',
     '期间余额覆盖需同时匹配账簿、会计期间、资产内码 ZCNM、当前任务及 WCQJ 大于参数阈值的条件。',
     array['不是所有资产必然被覆盖；未取得实际行命中与金额对账。', '本地模拟没有完整复刻客户期间任务流程。', '数据库日志逐次执行归属仍需独立核实。'], 30),
    ('rel-local-asset-v1', 'ev-local-finance-mock', 'asset-card-original-value',
     'LOCAL_SIMULATION', 'LOCAL_DEMO_NOT_CUSTOMER_VALIDATED', 'PUBLISHED_REDACTED',
     'finance_mock 独立合成数据；用于本地只读服务、授权及查询生命周期演示。',
     'apps/finance-query-backend/db/init.sql — finance_mock 合成样例', null,
     '当前模板的可执行范围仅为本地合成资产；与 2025 年客户应用观察分别留源。',
     array['不连接客户生产库或重放客户任务 SQL。', '不是客户真实金额、完整原业务逻辑或已完成客户对账。'], 40),
    ('rel-local-asset-draft', 'ev-pending-physical-structure', 'asset-card-original-value',
     'STATIC_DEFINITION', 'PENDING', 'GOVERNANCE_ONLY',
     '待补同版本物理结构、页面返回绑定及业务对账。',
     'outputs/asset-lineage-20261110/资产卡片数据字典到业务逻辑核验.md:53',
     '1a551b63b34e82cfffa8db5892318dc9b63f7a677c7e953fe64710fcc7bf420c',
     '物理列、主外键、实际页面绑定和同条件金额仍需联合核验。',
     array['治理待核记录，不进入活动模板或前台已发布证据 API。'], 10);

update finance_catalog_release set status = 'PUBLISHED', published_at = '2026-11-29T00:00:00Z'
 where release_id = 'rel-local-asset-v0';
update finance_catalog_release set status = 'PUBLISHED', published_at = '2026-11-29T00:01:00Z'
 where release_id = 'rel-local-asset-v1';

insert into finance_catalog_active(singleton, release_id) values (true, 'rel-local-asset-v1');
