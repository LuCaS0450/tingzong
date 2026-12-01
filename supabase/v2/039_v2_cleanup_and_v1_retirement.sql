-- 039: Retire legacy V1 public tables/functions, flatten V2 API wrappers,
-- trim internal imageProvenance paths from public catalog, allow movie_soundtrack
-- submissions, unify public_locations write gates, align profile visibility/counts,
-- and add author composite index on v2.content.
begin;
set local lock_timeout = '5s';

-- 1. Drop retired V1 public tables first (so their RLS policies release dependencies
--    on V1 helper functions), then drop retired V1 public functions.
--    Preserve V2 public.pilgrimage_v2*, public.personal_library_*, public.rls_auto_enable,
--    and PostGIS objects.
drop table if exists public.checkin_evidence;
drop table if exists public.likes;
drop table if exists public.comments;
drop table if exists public.favorites;
drop table if exists public.submissions;
drop table if exists public.deleted_checkins;
drop table if exists public.checkins;
drop table if exists public.media_assets;
drop table if exists public.reference_assets;
drop table if exists public.scenes;
drop table if exists public.places;
drop table if exists public.artists;
drop table if exists public.api_rate_limits;
drop table if exists public.profiles;

drop function if exists public.can_read_checkin(uuid);
drop function if exists public.consume_rate_limit(text, integer, integer);
drop function if exists public.create_checkin_checked(uuid, jsonb);
drop function if exists public.delete_checkin_checked(uuid, uuid, boolean);
drop function if exists public.is_active();
drop function if exists public.is_admin();
drop function if exists public.my_checkins_snapshot(uuid);
drop function if exists public.reserve_photo(uuid, uuid, integer, text);
drop function if exists public.reserve_reference(text, integer);
drop function if exists public.save_place(jsonb);

-- 2. Allow movie_soundtrack in submissions association_type constraint.
alter table v2.submissions
  drop constraint if exists submissions_association_type_check;
alter table v2.submissions
  add constraint submissions_association_type_check
  check (association_type in ('mv', 'album', 'song_title', 'lyric', 'movie_soundtrack'));

-- 3. Add missing author-oriented composite index for self, profile, and mine=true queries.
create index if not exists content_user_kind_created_idx
  on v2.content (user_id, kind, created_at desc, id);

-- 4. Trim v2.catalog() imageProvenance to only client-consumed public fields.
create or replace function v2.catalog()
 returns jsonb
 language sql
 stable security definer
 set search_path to 'v2', 'extensions', 'public'
as $function$
 select jsonb_build_object(
  'schemaVersion', 2,
  'artists', coalesce((select jsonb_agg(to_jsonb(a) order by a.id) from artists a), '[]'::jsonb),
  'places', coalesce((
   select jsonb_agg(jsonb_build_object(
    'id', l.id, 'name', l.name, 'city', l.city, 'country', l.country, 'address', l.address,
    'latitude', l.latitude, 'longitude', l.longitude, 'radiusMeters', l.checkin_radius_m,
    'precision', l.precision, 'description', l.description, 'coordinateSource', l.coordinate_source,
    'verified', l.verified,
    'scenes', coalesce((
     select jsonb_agg(jsonb_build_object(
      'id', s.id, 'artistId', s.artist_id, 'artistName', a.name, 'work', w.title, 'kind', s.kind,
      'timestampSeconds', s.timestamp_seconds, 'sourceUrl', s.source_url, 'imageUrl', s.image_url,
      'imageCredit', s.image_credit, 'imageStatus', s.image_status, 'note', s.note,
      'referenceKind', s.reference_kind, 'releaseYear', s.release_year, 'releaseType', s.release_type,
      'associationPrecision', s.association_precision, 'arrivalAnchorNote', s.arrival_anchor_note,
      'associationExcerpt', s.association_excerpt, 'canonicalWorkUrl', s.canonical_work_url,
      'verificationStatus', s.verification_status, 'overlayEligible', s.overlay_eligible,
      'imageWidth', s.image_width, 'imageHeight', s.image_height, 'thumbnailUrl', s.thumbnail_url,
      'aliases', s.aliases,
      'imageProvenance', jsonb_strip_nulls(jsonb_build_object(
       'performerCredit', s.image_provenance->'performerCredit',
       'versionTitle', s.image_provenance->'versionTitle',
       'associationSourceUrl', s.image_provenance->'associationSourceUrl',
       'editorialIntro', s.image_provenance->'editorialIntro'
      )),
      'displayArtwork', case when ra.id is null then null else jsonb_build_object(
       'id', ra.id, 'releaseTitle', ra.release_title, 'releaseYear', ra.release_year,
       'releaseType', ra.release_type, 'sourceUrl', ra.source_url, 'imageUrl', ra.image_url,
       'thumbnailUrl', ra.thumbnail_url, 'imageCredit', ra.image_credit,
       'imageStatus', ra.image_status, 'imageWidth', ra.image_width, 'imageHeight', ra.image_height,
       'imageProvenance', jsonb_strip_nulls(jsonb_build_object(
        'browsingKey', ra.image_provenance->'browsingKey'
       ))
      ) end
     ) order by s.id)
     from public_scenes s
     join artists a on a.id = s.artist_id
     join works w on w.id = s.work_id
     left join work_display_artworks da on da.work_id = s.work_id and da.artist_id = s.artist_id
     left join release_artworks ra on ra.id = da.artwork_id
     where s.location_id = l.id
    ), '[]'::jsonb)
   ) order by l.id)
   from public_locations l
  ), '[]'::jsonb)
 )
$function$;

-- 5. Flattened v2.read_api (no retired capsule/badge/challenge queries or wrapper layers).
create or replace function v2.read_api(actor uuid, action text, p jsonb)
 returns jsonb
 language plpgsql
 security definer
 set search_path to 'pg_catalog', 'v2', 'extensions', 'public'
as $function$
declare
 r jsonb;
 me v2.profiles;
 target uuid;
 q text = left(trim(coalesce(p->>'query', '')), 80);
begin
 if action in ('challenges', 'scrapbook') then raise exception '旧版挑战已下线'; end if;
 if action = 'content' and p->>'kind' = 'capsule' then raise exception '音乐胶囊已下线，功能已关闭'; end if;
 if action = 'config' then
  return (select to_jsonb(c) - 'max_storage_bytes' - 'capsule_creation_enabled' - 'challenge_enabled' from v2.app_config c);
 end if;
 if action = 'catalog' then return v2.catalog(); end if;
 if action = 'search' then
  with terms as (
   select l.id, l.name term from v2.public_locations l where verified
   union all select id, city from v2.public_locations where verified
   union all select id, country from v2.public_locations where verified
   union all select s.location_id, w.title from v2.public_scenes s join v2.works w on w.id = s.work_id
   union all select s.location_id, jsonb_array_elements_text(w.aliases) from v2.public_scenes s join v2.works w on w.id = s.work_id
   union all select s.location_id, jsonb_array_elements_text(s.aliases) from v2.public_scenes s
   union all select s.location_id, s.association_excerpt from v2.public_scenes s where s.association_excerpt <> ''
   union all select s.location_id, a.name from v2.public_scenes s join v2.artists a on a.id = s.artist_id
   union all select s.location_id, jsonb_array_elements_text(a.aliases) from v2.public_scenes s join v2.artists a on a.id = s.artist_id
  ), ranks as (
   select id, term, case
    when lower(term) = lower(q) then 100.0
    when lower(term) like lower(q) || '%' then 90.0
    when position(lower(q) in lower(term)) > 0 then 80.0
    when length(q) between 2 and 8 and abs(length(term) - length(q)) <= 1
     and extensions.levenshtein_less_equal(lower(left(term, 100)), lower(q), 1) <= 1 then 65.0
    else extensions.similarity(lower(term), lower(q)) * 60.0 end score
   from terms
  ), best as (
   select distinct on (id) id, term, score from ranks where q = '' or score >= 18 order by id, score desc
  )
  select coalesce(jsonb_agg(to_jsonb(t)), '[]'::jsonb) into r from (
   select b.id, b.term matched, b.score from best b join v2.public_locations l on l.id = b.id where l.verified order by b.score desc, b.id limit 100
  ) t;
  return r;
 end if;
 me = v2.require_member(actor);
 if action = 'self' then
  return to_jsonb(me) || jsonb_build_object(
   'favorites', coalesce((select jsonb_agg(location_id) from v2.favorites where user_id = actor), '[]'::jsonb),
   'visit_count', (select count(*) from v2.content where user_id = actor and kind = 'visit'),
   'recreation_count', (select count(*) from v2.content where user_id = actor and kind = 'recreation'),
   'image_count', (select count(*) from v2.media_assets where user_id = actor)
  );
 end if;
 if action = 'profile' then
  target = (p->>'id')::uuid;
  select jsonb_build_object(
   'id', prof.id,
   'nickname', case when prof.status = 'active' then prof.nickname else '账号已停用' end,
   'bio', prof.bio,
   'visit_count', case when prof.status <> 'active' then 0 else (
    select count(*) from v2.content c
    where c.user_id = target and c.kind = 'visit' and c.visibility = 'public' and not c.is_hidden
     and (length(trim(c.body)) > 0 or c.media_id is not null) and c.verified_at is not null
   ) end,
   'recreation_count', case when prof.status <> 'active' then 0 else (
    select count(*) from v2.content c
    where c.user_id = target and c.kind = 'recreation' and c.visibility = 'public' and not c.is_hidden
   ) end,
   'recreations', case when prof.status <> 'active' then '[]'::jsonb else coalesce((
    select jsonb_agg(v2.content_json(c, actor) order by c.created_at desc, c.id)
    from v2.content c
    where c.user_id = target and c.kind = 'recreation' and c.visibility = 'public' and not c.is_hidden
     and v2.visible(c, actor)
   ), '[]'::jsonb) end,
   'visits', case when prof.status <> 'active' then '[]'::jsonb else coalesce((
    select jsonb_agg(v2.content_json(c, actor) order by c.created_at desc, c.id)
    from v2.content c
    where c.user_id = target and c.kind = 'visit' and c.visibility = 'public' and not c.is_hidden
     and (length(trim(c.body)) > 0 or c.media_id is not null) and c.verified_at is not null
     and v2.visible(c, actor)
   ), '[]'::jsonb) end
  ) into r from v2.profiles prof where prof.id = target and prof.status <> 'deleting';
  if r is null then raise exception '该用户已注销'; end if;
  return r;
 end if;
 if action = 'content' then
  select coalesce(jsonb_agg(v2.content_json(c, actor) order by c.created_at desc, c.id), '[]'::jsonb) into r from (
   select * from v2.content c where v2.visible(c, actor) and
    (not coalesce((p->>'mine')::boolean, false) or c.user_id = actor) and
    (coalesce(p->>'kind', '') = '' or c.kind = p->>'kind') and
    (coalesce(p->>'location_id', '') = '' or c.location_id = p->>'location_id')
   order by created_at desc, id limit 30 offset least(greatest(coalesce((p->>'offset')::integer, 0), 0), 10000)
  ) c;
  return r;
 end if;
 if action = 'nearby' then
  if not ((p->>'latitude')::double precision between -90 and 90 and (p->>'longitude')::double precision between -180 and 180) then
   raise exception '坐标无效';
  end if;
  return jsonb_build_object(
   'locations', coalesce((
    select jsonb_agg(l.id) from v2.public_locations l
    where extensions.st_dwithin(l.geo, extensions.st_setsrid(extensions.st_makepoint((p->>'longitude')::double precision, (p->>'latitude')::double precision), 4326)::extensions.geography, 10000)
   ), '[]'::jsonb),
   'capsules', '[]'::jsonb
  );
 end if;
 if action = 'submissions' then
  return coalesce((select jsonb_agg(to_jsonb(s) order by created_at desc) from v2.submissions s where user_id = actor), '[]'::jsonb);
 end if;
 if action = 'media' then
  select jsonb_build_object('path', m.path) into r from v2.media_assets m
  where id = (p->>'id')::uuid and state = 'ready' and (
   exists(select 1 from v2.content c where c.media_id = m.id and (v2.visible(c, actor) or (me.role = 'admin' and me.status = 'active' and c.visibility = 'public' and c.is_hidden)))
   or exists(select 1 from v2.submissions s where s.media_id = m.id and (s.user_id = actor or (me.role = 'admin' and me.status = 'active')))
  );
  if r is null then raise exception '图片不存在或无权访问'; end if;
  return r;
 end if;
 if action = 'admin' then
  if me.role <> 'admin' or me.status <> 'active' then raise exception '需要管理员权限'; end if;
  return jsonb_build_object(
   'users', coalesce((select jsonb_agg(to_jsonb(x)) from (select id, nickname, role, status from v2.profiles order by created_at desc limit 100) x), '[]'::jsonb),
   'reports', coalesce((select jsonb_agg(to_jsonb(x)) from (select * from v2.reports order by created_at desc limit 100) x), '[]'::jsonb),
   'submissions', coalesce((select jsonb_agg(to_jsonb(x)) from (select * from v2.submissions order by created_at desc limit 100) x), '[]'::jsonb),
   'hidden', coalesce((select jsonb_agg(v2.content_json(c, actor)) from v2.content c where is_hidden and visibility = 'public'), '[]'::jsonb),
   'config', (select to_jsonb(c) - 'capsule_creation_enabled' - 'challenge_enabled' from v2.app_config c),
   'storage_bytes', (select coalesce(sum(size_bytes), 0) from v2.media_assets)
  );
 end if;
 raise exception '未知读取操作';
end $function$;

-- 6. Flattened v2.write_api (unified public_locations gate, movie_soundtrack support,
--    clean retirement guards, no dead badge/capsule/challenge code).
create or replace function v2.write_api(actor uuid, action text, p jsonb)
 returns jsonb
 language plpgsql
 security definer
 set search_path to 'pg_catalog', 'v2', 'extensions', 'public'
as $function$
declare
 me v2.profiles;
 cfg v2.app_config;
 c v2.content;
 l v2.locations;
 s v2.scenes;
 asset uuid;
 old_asset uuid;
 fix extensions.geography;
 dist double precision;
 new_id uuid;
 result jsonb;
 sub v2.submissions;
begin
 if action = 'revoke_badge' then raise exception '徽章已下线，功能已关闭'; end if;
 if action = 'create_capsule' or (action = 'admin_config' and p ? 'capsule_creation_enabled') then
  raise exception '音乐胶囊已下线，功能已关闭';
 end if;
 if action = 'answer' or (action = 'admin_config' and p ? 'challenge_enabled') then
  raise exception '旧版挑战已下线';
 end if;
 select * into me from v2.profiles where profiles.id = actor;
 if action <> 'account_begin' then me = v2.require_member(actor); elsif me.id is null then raise exception '请先登录'; end if;
 select * into cfg from v2.app_config;
 if cfg.maintenance_mode and me.role <> 'admin' and action not in ('account_begin', 'account_finalize') then
  raise exception '服务维护中，请稍后再试';
 end if;
 if action not in ('favorite', 'delete_content', 'make_private', 'account_begin', 'profile_update', 'admin_status', 'admin_config', 'admin_hide', 'review_submission', 'resolve_report', 'media_reserve', 'media_ready', 'media_cancel') then
  perform v2.require_member(actor, true);
 end if;
 perform v2.throttle(actor::text || ':' || action, 60, 60);
 if action = 'profile_update' then
  if me.status <> 'active' then raise exception '账号已停用'; end if;
  if length(trim(coalesce(p->>'nickname', ''))) not between 2 and 32 or length(coalesce(p->>'bio', '')) > 200 then
   raise exception '昵称需2–32字，简介最多200字';
  end if;
  update v2.profiles set nickname = trim(p->>'nickname'), bio = coalesce(p->>'bio', '') where profiles.id = actor;
  return v2.read_api(actor, 'self', '{}'::jsonb);
 end if;
 if action = 'favorite' then
  if coalesce((p->>'enabled')::boolean, false) then
   if not exists(select 1 from v2.public_locations where id = p->>'location_id') then
    raise exception '地点尚待核实或不存在';
   end if;
   insert into v2.favorites values (actor, p->>'location_id') on conflict do nothing;
  else
   delete from v2.favorites where user_id = actor and location_id = p->>'location_id';
  end if;
  return '{}'::jsonb;
 end if;
 if action = 'create_message' then
  if not exists(select 1 from v2.public_locations where id = p->>'location_id') then
   raise exception '地点尚待核实或不存在';
  end if;
  new_id = (p->>'id')::uuid;
  if new_id is null then raise exception '缺少提交编号'; end if;
  if exists(select 1 from v2.content where content.id = new_id and user_id = actor) then
   return (select v2.content_json(x, actor) from v2.content x where x.id = new_id);
  end if;
  if length(trim(coalesce(p->>'body', ''))) not between 1 and 1000 then
   raise exception '请填写1–1000字内容';
  end if;
  insert into v2.content(id, kind, user_id, location_id, body, song, artist, place_name, visibility)
  values (new_id, 'message', actor, p->>'location_id', trim(p->>'body'), coalesce(p->>'song', ''), coalesce(p->>'artist', ''), coalesce(p->>'place_name', ''), 'public')
  returning * into c;
  return v2.content_json(c, actor);
 end if;
 if action in ('verify_visit', 'publish_recreation') then
  asset = nullif(p->>'media_id', '')::uuid;
  if action = 'publish_recreation' then
   select * into s from v2.public_scenes where public_scenes.id = p->>'scene_id';
   if s.id is null or s.image_url is null or not s.overlay_eligible then
    raise exception '此场景暂不支持原机位复刻';
   end if;
   select * into l from v2.public_locations where public_locations.id = s.location_id;
  else
   select * into l from v2.public_locations where public_locations.id = p->>'location_id';
  end if;
  if l.id is null then raise exception '地点不存在'; end if;
  perform pg_advisory_xact_lock(hashtextextended(actor::text || l.id, 0));
  if action = 'publish_recreation' then
   select * into c from v2.content where user_id = actor and kind = 'recreation' and scene_id = s.id for update;
   if c.is_hidden then raise exception '此内容已隐藏，请联系管理员'; end if;
   if asset is null then raise exception '请选择一张复刻照片'; end if;
  else
   select * into c from v2.content where user_id = actor and kind = 'visit' and location_id = l.id for update;
   if c.is_hidden then raise exception '此内容已隐藏，请联系管理员'; end if;
  end if;
  if asset is not null and c.media_id = asset then return v2.content_json(c, actor); end if;
  perform v2.check_media(actor, asset);
  if c.id is null then
   fix = v2.validate_fix(p->'fix');
   dist = extensions.st_distance(fix, l.geo);
   if dist > l.checkin_radius_m then raise exception '还没有进入该地点的认证范围'; end if;
   insert into v2.content(kind, user_id, location_id, verified_at, accuracy_m, distance_m)
   values ('visit', actor, l.id, now(), (p->'fix'->>'accuracy')::double precision, dist)
   on conflict (user_id, location_id) where kind = 'visit' do nothing;
  end if;
  if action = 'verify_visit' then
   old_asset = c.media_id;
   update v2.content
   set body = coalesce(p->>'body', ''), media_id = coalesce(asset, media_id),
       visibility = coalesce(p->>'visibility', 'private'), updated_at = now()
   where user_id = actor and location_id = l.id and kind = 'visit' and not is_hidden
   returning * into c;
   if asset is not null and old_asset is distinct from asset then
    perform v2.retire_media(old_asset);
    delete from v2.likes where content_id = c.id;
   end if;
  elsif c.id is null then
   insert into v2.content(kind, user_id, location_id, scene_id, media_id, body, visibility, verified_at, accuracy_m, distance_m)
   values ('recreation', actor, l.id, s.id, asset, coalesce(p->>'body', ''), coalesce(p->>'visibility', 'private'), now(), (p->'fix'->>'accuracy')::double precision, dist)
   returning * into c;
  else
   old_asset = c.media_id;
   delete from v2.likes where content_id = c.id;
   update v2.content
   set media_id = asset, body = coalesce(p->>'body', body), visibility = coalesce(p->>'visibility', visibility),
       version = version + 1, updated_at = now()
   where content.id = c.id returning * into c;
   perform v2.retire_media(old_asset);
  end if;
  return v2.content_json(c, actor);
 end if;
 if action in ('update_content', 'delete_content', 'make_private', 'like', 'report') then
  select * into c from v2.content where content.id = (p->>'id')::uuid for update;
  if c.id is null then
   if action = 'delete_content' then return '{}'::jsonb; end if;
   raise exception '内容不存在';
  end if;
  if action in ('update_content', 'delete_content', 'make_private') then
   if c.user_id is distinct from actor then raise exception '只能管理自己的内容'; end if;
   if action = 'delete_content' then
    perform v2.retire_media(c.media_id);
    if c.kind = 'visit' then
     update v2.content set body = '', media_id = null, visibility = 'private', version = version + 1, updated_at = now() where content.id = c.id;
     delete from v2.likes where content_id = c.id;
    else
     delete from v2.content where content.id = c.id;
    end if;
    return '{}'::jsonb;
   end if;
   if action = 'make_private' then
    if c.kind not in ('visit', 'recreation') then raise exception '此内容不支持私密'; end if;
    update v2.content set visibility = 'private', updated_at = now() where content.id = c.id;
    return '{}'::jsonb;
   end if;
   if c.is_hidden then raise exception '此内容已隐藏，不能自行修改或恢复'; end if;
   if c.kind = 'message' and length(trim(coalesce(p->>'body', c.body))) = 0 then raise exception '内容不能为空'; end if;
   asset = nullif(p->>'media_id', '')::uuid;
   if asset is not null and asset is distinct from c.media_id then
    if c.kind <> 'visit' then raise exception '请使用复刻替换入口更新图片'; end if;
    perform v2.check_media(actor, asset);
    perform v2.retire_media(c.media_id);
    delete from v2.likes where content_id = c.id;
   end if;
   if length(coalesce(p->>'body', c.body)) > 1000 then raise exception '文字最多1000字'; end if;
   if coalesce((p->>'clear_media')::boolean, false) and c.kind = 'visit' then
    perform v2.retire_media(c.media_id);
    update v2.content set media_id = null where content.id = c.id;
    delete from v2.likes where content_id = c.id;
   end if;
   update v2.content
   set body = coalesce(p->>'body', body), song = coalesce(p->>'song', song),
       artist = coalesce(p->>'artist', artist), place_name = coalesce(p->>'place_name', place_name),
       media_id = coalesce(asset, media_id),
       visibility = case when kind = 'message' then 'public' else coalesce(p->>'visibility', visibility) end,
       version = version + 1, updated_at = now()
   where content.id = c.id returning * into c;
   return v2.content_json(c, actor);
  end if;
  if not v2.visible(c, actor) or c.is_hidden or c.visibility <> 'public' then raise exception '此内容不能互动'; end if;
  if action = 'like' then
   if coalesce((p->>'enabled')::boolean, false) then
    insert into v2.likes values (actor, c.id) on conflict do nothing;
   else
    delete from v2.likes where user_id = actor and content_id = c.id;
   end if;
   return '{}'::jsonb;
  end if;
  insert into v2.reports(reporter_id, target_id, target_version, target_kind, reason, snapshot)
  values (actor, c.id, c.version, c.kind, p->>'reason', jsonb_build_object('body', c.body, 'song', c.song, 'kind', c.kind, 'media_id', c.media_id))
  on conflict do nothing;
  return '{}'::jsonb;
 end if;
 if action = 'submit' then
  if not cfg.submission_enabled then raise exception '投稿暂时关闭'; end if;
  if exists(select 1 from v2.submissions where submissions.id = (p->>'id')::uuid and user_id = actor) then return '{}'::jsonb; end if;
  if length(trim(coalesce(p->>'artist', ''))) = 0 or length(trim(coalesce(p->>'title', ''))) = 0 or length(trim(coalesce(p->>'place_name', ''))) = 0 then
   raise exception '请填写歌手、作品和地点';
  end if;
  if nullif(p->>'association_type', '') is not null and p->>'association_type' not in ('mv', 'album', 'song_title', 'lyric', 'movie_soundtrack') then
   raise exception '关联类型无效';
  end if;
  if length(coalesce(p->>'association_excerpt', '')) > 200 or (p->>'association_type' in ('song_title', 'lyric') and length(trim(coalesce(p->>'association_excerpt', ''))) = 0) then
   raise exception '请填写200字以内的歌名或歌词依据';
  end if;
  asset = nullif(p->>'media_id', '')::uuid;
  perform v2.check_media(actor, asset);
  insert into v2.submissions(id, user_id, submission_type, location_id, artist, title, place_name, description, source_url, latitude, longitude, media_id, association_type, association_excerpt, canonical_work_url)
  values ((p->>'id')::uuid, actor, p->>'submission_type', nullif(p->>'location_id', ''), left(p->>'artist', 100), left(p->>'title', 100), left(p->>'place_name', 100), left(coalesce(p->>'description', ''), 2000), left(coalesce(p->>'source_url', ''), 1000), nullif(p->>'latitude', '')::double precision, nullif(p->>'longitude', '')::double precision, asset, nullif(p->>'association_type', ''), coalesce(p->>'association_excerpt', ''), left(coalesce(p->>'canonical_work_url', ''), 1000))
  on conflict (id) do nothing;
  return '{}'::jsonb;
 end if;
 if action in ('admin_status', 'admin_config', 'admin_hide', 'review_submission', 'resolve_report') then
  if me.role <> 'admin' or me.status <> 'active' then raise exception '需要管理员权限'; end if;
  if action = 'admin_status' then
   if (p->>'id')::uuid = actor or exists(select 1 from v2.profiles where profiles.id = (p->>'id')::uuid and role = 'admin') then
    raise exception '不能在App中停用管理员';
   end if;
   update v2.profiles set status = case when (p->>'disabled')::boolean then 'disabled' else 'active' end where profiles.id = (p->>'id')::uuid;
  elsif action = 'admin_config' then
   update v2.app_config
   set registration_enabled = coalesce((p->>'registration_enabled')::boolean, registration_enabled),
       image_upload_enabled = coalesce((p->>'image_upload_enabled')::boolean, image_upload_enabled),
       submission_enabled = coalesce((p->>'submission_enabled')::boolean, submission_enabled),
       maintenance_mode = coalesce((p->>'maintenance_mode')::boolean, maintenance_mode)
   where app_config.id = true;
  elsif action = 'admin_hide' then
   update v2.content set is_hidden = (p->>'hidden')::boolean where content.id = (p->>'id')::uuid and visibility = 'public';
  elsif action = 'review_submission' then
   select * into sub from v2.submissions where submissions.id = (p->>'id')::uuid for update;
   if sub.status <> 'pending' then raise exception '投稿已处理'; end if;
   if p->>'status' = 'approved' and not exists(select 1 from v2.public_locations where public_locations.id = p->>'linked_location_id') then
    raise exception '请先在Dashboard录入目录并提供有效地点编号';
   end if;
   if p->>'status' not in ('approved', 'rejected') then raise exception '审核状态无效'; end if;
   update v2.submissions
   set status = p->>'status', linked_location_id = nullif(p->>'linked_location_id', ''), review_note = left(coalesce(p->>'review_note', ''), 500)
   where submissions.id = sub.id;
  elsif action = 'resolve_report' then
   update v2.reports set status = p->>'status' where reports.id = (p->>'id')::uuid;
  end if;
  insert into v2.audit_log(actor_id, action, target_id, detail) values (actor, action, p->>'id', p);
  return '{}'::jsonb;
 end if;
 if action = 'media_reserve' then
  perform v2.require_member(actor, true);
  select * into cfg from v2.app_config for update;
  if not cfg.image_upload_enabled then raise exception '图片上传暂时关闭'; end if;
  select to_jsonb(m) into result from v2.media_assets m where user_id = actor and request_id = (p->>'request_id')::uuid;
  if result is not null then
   if result->>'state' = 'deleting' then raise exception '上一次图片正在清理，请稍后手动重试'; end if;
   if result->>'sha256' <> p->>'sha256' or (result->>'size_bytes')::integer <> (p->>'size_bytes')::integer then
    raise exception '上传编号已经用于另一张图片，请重新选择';
   end if;
   return result;
  end if;
  if (select count(*) from v2.media_assets where user_id = actor) >= cfg.max_images_per_user then
   raise exception '云端图片已达100张，请先删除不需要的图片';
  end if;
  if (select coalesce(sum(size_bytes), 0) from v2.media_assets) + (p->>'size_bytes')::integer > cfg.max_storage_bytes then
   raise exception '免费存储空间不足，已暂停新图片';
  end if;
  new_id = gen_random_uuid();
  insert into v2.media_assets(id, user_id, path, size_bytes, sha256, request_id)
  values (new_id, actor, actor::text || '/' || new_id::text || '.jpg', (p->>'size_bytes')::integer, p->>'sha256', (p->>'request_id')::uuid)
  returning to_jsonb(media_assets.*) into result;
  return result;
 end if;
 if action = 'media_ready' then
  perform v2.require_member(actor, true);
  if not cfg.image_upload_enabled then raise exception '图片上传暂时关闭'; end if;
  update v2.media_assets set state = 'ready' where media_assets.id = (p->>'id')::uuid and user_id = actor and state in ('reserved', 'ready');
  if not found then raise exception '图片预留已失效，请手动重试上传'; end if;
  return '{}'::jsonb;
 end if;
 if action = 'media_cancel' then
  update v2.media_assets set state = 'deleting'
  where media_assets.id = (p->>'id')::uuid and user_id = actor
   and not exists(select 1 from v2.content where media_id = media_assets.id)
   and not exists(select 1 from v2.submissions where media_id = media_assets.id);
  return '{}'::jsonb;
 end if;
 if action = 'account_begin' then
  update v2.profiles set status = 'deleting' where profiles.id = actor;
  update v2.media_assets set state = 'deleting' where user_id = actor;
  return jsonb_build_object('paths', coalesce((select jsonb_agg(path) from v2.media_assets where user_id = actor), '[]'::jsonb));
 end if;
 raise exception '未知写入操作';
end $function$;

-- 7. Remove obsolete nested wrapper functions now replaced by flattened read_api/write_api.
drop function if exists v2.read_api_before_capsules(uuid, text, jsonb);
drop function if exists v2.read_api_before_tingzong(uuid, text, jsonb);
drop function if exists v2.write_api_before_capsules(uuid, text, jsonb);
drop function if exists v2.write_api_before_tingzong(uuid, text, jsonb);

revoke all on function v2.catalog() from public;
revoke all on function v2.read_api(uuid, text, jsonb) from public;
revoke all on function v2.write_api(uuid, text, jsonb) from public;

commit;
