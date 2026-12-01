\set ON_ERROR_STOP on
begin;
set local search_path=v2,extensions,public;
create schema test;
create function test.ok(label text,value boolean) returns void language plpgsql as $$begin if value is distinct from true then raise exception 'FAIL: %',label;end if;raise notice 'PASS: %',label;end$$;
create function test.reject(label text,statement text,expected text) returns void language plpgsql as $$
declare caught boolean=false;
begin
 begin execute statement;exception when others then
  if position(expected in sqlerrm)=0 then raise exception 'FAIL: %, unexpected: %',label,sqlerrm;end if;caught=true;
 end;
 perform test.ok(label,caught);
end$$;
create function test.fix(lat double precision default 30,lon double precision default 120,acc integer default 10) returns jsonb language sql as $$select jsonb_build_object('latitude',lat,'longitude',lon,'accuracy',acc,'capturedAt',now(),'ageMillis',0,'mock',false)$$;
create function test.asset(actor uuid) returns uuid language plpgsql as $$declare r jsonb;begin r=public.pilgrimage_v2(actor,'media_reserve',jsonb_build_object('request_id',gen_random_uuid(),'size_bytes',100,'sha256',repeat('a',64)));perform public.pilgrimage_v2(actor,'media_ready',r);return (r->>'id')::uuid;end$$;

insert into auth.users(id,email_confirmed_at) values
 ('11111111-1111-1111-1111-111111111111',now()),
 ('22222222-2222-2222-2222-222222222222',now()),
 ('33333333-3333-3333-3333-333333333333',now());
insert into profiles(id,nickname,role) values
 ('11111111-1111-1111-1111-111111111111','旅人甲','member'),
 ('22222222-2222-2222-2222-222222222222','旅人乙','member'),
 ('33333333-3333-3333-3333-333333333333','管理员','admin');

insert into locations(id,name,city,country,latitude,longitude,verified) values
 ('test-place','隔离测试地点','测试城市','中国',30,120,true),
 ('test-unverified','未核实测试地点','测试城市','中国',30.01,120.01,false);
insert into artists values('test-artist','测试歌手','[]');
insert into works(id,title) values('test-work','测试作品');
insert into scenes(id,location_id,work_id,artist_id,image_url,image_credit,image_width,image_height,association_precision,verification_status,image_status,overlay_eligible,image_provenance) values
 ('test-scene','test-place','test-work','test-artist','https://example.invalid/reference.jpg','测试参考图',640,360,'camera','verified','approved',true,
  jsonb_build_object(
   'sha256',repeat('a',64),'byteSize',12345,'userReview',jsonb_build_object('decision','approved'),
   'originalSourceUrl','https://example.invalid/source','acquisitionUrl','https://example.invalid/acq',
   'rightsHolder','测试版权方','useBasis','测试校验','performerCredit','测试歌手',
   'nativeFrameReceipt','.private/should-not-leak.json'
  )),
 ('test-unverified-scene','test-unverified','test-work','test-artist','https://example.invalid/reference.jpg','未核实参考图',640,360,'unverified','pending','pending',false,'{}'::jsonb);

select test.ok('real PostGIS extension',postgis_version() like '3.%');
select test.ok('V1 public tables retired',not exists(select 1 from information_schema.tables where table_schema='public' and table_name in ('profiles','artists','places','scenes','checkins')));
select test.ok('guest catalog includes test-place and strips internal provenance',
 exists(select 1 from jsonb_array_elements(public.pilgrimage_v2(null,'catalog')->'places') p where p->>'id'='test-place')
 and not exists(select 1 from jsonb_array_elements(public.pilgrimage_v2(null,'catalog')->'places') p where p->>'id'='test-unverified')
 and position('.private/' in (public.pilgrimage_v2(null,'catalog'))::text)=0
 and position('reviewed-originals-private' in (public.pilgrimage_v2(null,'catalog'))::text)=0);
select test.reject('guest cannot read UGC',$q$select public.pilgrimage_v2(null,'content')$q$,'请先登录');
select test.ok('no direct answer grants',not has_table_privilege('authenticated','v2.questions','select'));
select test.ok('no direct role writes',not has_table_privilege('authenticated','v2.profiles','update'));
select test.ok('cannot spoof RPC actor',not has_function_privilege('authenticated','public.pilgrimage_v2(uuid,text,jsonb)','execute'));

-- Auth signup guard
update app_config set registration_enabled=false;
select test.ok('Auth hook closes registration',(public.pilgrimage_before_user_created('{}')->'error'->>'http_code')::int=403);
select test.ok('registration allowlist has no client grants',not has_table_privilege('authenticated','v2.registration_allowlist','select') and not has_table_privilege('anon','v2.registration_guard','select'));
update app_config set registration_enabled=true;
update registration_guard set test_mode=true;
insert into registration_allowlist values('qa+v2@example.invalid',now()+interval '1 hour') on conflict (email) do update set expires_at=excluded.expires_at;
select test.ok('test hook rejects non-allowlisted Auth API signup',(public.pilgrimage_before_user_created('{"user":{"email":"other@example.invalid"}}')->'error'->>'http_code')::int=403);
select test.ok('test hook accepts allowlisted case-normalized email',public.pilgrimage_before_user_created('{"user":{"email":"QA+V2@example.invalid"}}')='{}');
update registration_allowlist set expires_at=now()-interval '1 second' where email='qa+v2@example.invalid';
select test.ok('expired test invitation cannot register',(public.pilgrimage_before_user_created('{"user":{"email":"qa+v2@example.invalid"}}')->'error'->>'http_code')::int=403);
update registration_guard set test_mode=false;
update app_config set registration_enabled=false;

-- GPS validation
select test.ok('accuracy 100 accepted',validate_fix(test.fix(30,120,100)) is not null);
select test.reject('accuracy over 100 rejected',$q$select validate_fix(test.fix(30,120,101))$q$,'精度');
select test.reject('old GPS rejected',$q$select validate_fix(test.fix()||'{"ageMillis":120001}')$q$,'过期');
select test.reject('mock GPS rejected',$q$select validate_fix(test.fix()||'{"mock":true}')$q$,'模拟');
select test.reject('future timestamp rejected',$q$select validate_fix(test.fix()||jsonb_build_object('capturedAt',now()+interval '1 minute'))$q$,'过期');

do $$
declare
 a uuid='11111111-1111-1111-1111-111111111111';
 b uuid='22222222-2222-2222-2222-222222222222';
 admin uuid='33333333-3333-3333-3333-333333333333';
 r jsonb; p jsonb; message uuid; visit uuid; recreation uuid; asset1 uuid; asset2 uuid; point geography; sub_id uuid;
begin
 -- Admin feature flags
 perform public.pilgrimage_v2(admin,'admin_config','{"image_upload_enabled":false}');
 perform test.ok('admin feature update selects singleton row',(select image_upload_enabled=false and registration_enabled=false from app_config where id=true));
 perform test.reject('member cannot change feature flags',format('select public.pilgrimage_v2(%L,''admin_config'',''{"image_upload_enabled":true}'')',a),'管理员');
 perform public.pilgrimage_v2(admin,'admin_config','{"image_upload_enabled":true}');
 perform test.ok('admin feature update creates audit',exists(select 1 from audit_log where actor_id=admin and action='admin_config'));

 -- Retired endpoints stay cleanly rejected
 perform test.reject('retired challenges rejected',format('select public.pilgrimage_v2(%L,''challenges'')',a),'已下线');
 perform test.reject('retired scrapbook rejected',format('select public.pilgrimage_v2(%L,''scrapbook'')',a),'已下线');
 perform test.reject('retired answer rejected',format('select public.pilgrimage_v2(%L,''answer'',''{}'')',a),'已下线');
 perform test.reject('retired create_capsule rejected',format('select public.pilgrimage_v2(%L,''create_capsule'',''{}'')',a),'已下线');
 perform test.reject('retired revoke_badge rejected',format('select public.pilgrimage_v2(%L,''revoke_badge'',''{}'')',a),'已下线');
 perform test.reject('retired capsule content filter rejected',format('select public.pilgrimage_v2(%L,''content'',''{"kind":"capsule"}'')',a),'已下线');

 -- Public locations write gate
 perform test.reject('cannot favorite unverified location',format('select public.pilgrimage_v2(%L,''favorite'',''{"location_id":"test-unverified","enabled":true}'')',a),'尚待核实');
 perform test.reject('cannot message unverified location',format('select public.pilgrimage_v2(%L,''create_message'',%L)',a,jsonb_build_object('id',gen_random_uuid(),'location_id','test-unverified','body','测试')::text),'尚待核实');

 -- Messages & Favorites
 p=jsonb_build_object('id',gen_random_uuid(),'location_id','test-place','body','留言','song','歌曲');
 r=public.pilgrimage_v2(a,'create_message',p); message=(r->>'id')::uuid;
 perform test.ok('message retry idempotent',(public.pilgrimage_v2(a,'create_message',p)->>'id')::uuid=message);
 perform test.reject('one message per place',format('select public.pilgrimage_v2(%L,''create_message'',%L)',a,(p||jsonb_build_object('id',gen_random_uuid()))::text),'duplicate');
 perform test.reject('cannot edit another author',format('select public.pilgrimage_v2(%L,''update_content'',%L)',b,jsonb_build_object('id',message,'body','篡改')::text),'自己的');
 perform public.pilgrimage_v2(a,'favorite','{"location_id":"test-place","enabled":true}');
 perform test.ok('favorites isolated',not ((public.pilgrimage_v2(b,'self')->'favorites') ? 'test-place'));

 -- Nearby returns locations and empty capsules
 r=public.pilgrimage_v2(a,'nearby','{"latitude":30,"longitude":120}');
 perform test.ok('nearby finds public location with empty capsules',(r->'locations') ? 'test-place' and jsonb_array_length(r->'capsules')=0);

 -- Submissions including movie_soundtrack
 sub_id=gen_random_uuid();
 perform public.pilgrimage_v2(a,'submit',jsonb_build_object(
  'id',sub_id,'submission_type','new_location','artist','测试歌手','title','测试电影插曲',
  'place_name','测试电影取景地','association_type','movie_soundtrack','description','电影原声核实来源'
 ));
 perform test.ok('movie_soundtrack submission accepted',exists(select 1 from v2.submissions where id=sub_id and association_type='movie_soundtrack'));

 -- Visit verification & certification
 point=st_project(validate_fix(test.fix()),200.01,0);
 p=jsonb_build_object('location_id','test-place','fix',test.fix(st_y(point::geometry),st_x(point::geometry)));
 perform test.reject('200m outer boundary',format('select public.pilgrimage_v2(%L,''verify_visit'',%L)',a,p::text),'认证范围');
 point=st_project(validate_fix(test.fix()),199.99,0);
 p=jsonb_build_object('location_id','test-place','fix',test.fix(st_y(point::geometry),st_x(point::geometry)));
 r=public.pilgrimage_v2(a,'verify_visit',p); visit=(r->>'id')::uuid;
 perform test.ok('200m inner boundary',visit is not null);
 perform test.ok('raw GPS not stored in visit',r->>'latitude' is null and r->>'longitude' is null and r->>'distance_m' is not null);
 perform test.ok('private visit not visible to B',jsonb_array_length(public.pilgrimage_v2(b,'content','{"location_id":"test-place","kind":"visit"}'))=0);
 perform test.ok('admin has no private photo access',jsonb_array_length(public.pilgrimage_v2(admin,'content','{"location_id":"test-place","kind":"visit"}'))=0);
 perform test.ok('profile hides private visits from counts and list',
  (public.pilgrimage_v2(b,'profile',jsonb_build_object('id',a))->>'visit_count')::int=0
  and jsonb_array_length(public.pilgrimage_v2(b,'profile',jsonb_build_object('id',a))->'visits')=0);
 perform public.pilgrimage_v2(a,'update_content',jsonb_build_object('id',visit,'body','到此一游','visibility','public'));
 perform test.ok('profile shows public visit with body in counts and list',
  (public.pilgrimage_v2(b,'profile',jsonb_build_object('id',a))->>'visit_count')::int=1
  and jsonb_array_length(public.pilgrimage_v2(b,'profile',jsonb_build_object('id',a))->'visits')=1);
 perform public.pilgrimage_v2(a,'delete_content',jsonb_build_object('id',visit));
 perform test.ok('deleting visit note preserves certification',exists(select 1 from content where id=visit and verified_at is not null));

 -- Media upload reservation, cancellation, abort, recreation & moderation
 asset1=test.asset(a);
 perform test.ok('ready upload reservation is idempotent',(public.pilgrimage_v2(a,'media_reserve',jsonb_build_object('request_id',(select request_id from media_assets where id=asset1),'size_bytes',100,'sha256',repeat('a',64)))->>'id')::uuid=asset1);
 perform test.reject('request ID cannot change image bytes',format('select public.pilgrimage_v2(%L,''media_reserve'',%L)',a,jsonb_build_object('request_id',(select request_id from media_assets where id=asset1),'size_bytes',100,'sha256',repeat('b',64))::text),'另一张图片');
 perform public.pilgrimage_v2(a,'media_cancel',jsonb_build_object('id',asset1));
 perform test.reject('cancelled reservation reports cleanup instead of duplicate',format('select public.pilgrimage_v2(%L,''media_reserve'',%L)',a,jsonb_build_object('request_id',(select request_id from media_assets where id=asset1),'size_bytes',100,'sha256',repeat('a',64))::text),'正在清理');
 perform test.reject('cancelled reservation cannot become ready',format('select public.pilgrimage_v2(%L,''media_ready'',%L)',a,jsonb_build_object('id',asset1)::text),'预留已失效');
 p=jsonb_build_object('request_id',(select request_id from media_assets where id=asset1),'size_bytes',100,'sha256',repeat('a',64));
 perform public.pilgrimage_v2_cleanup(a,'removed',asset1);
 r=public.pilgrimage_v2(a,'media_reserve',p);
 p=public.pilgrimage_v2_cleanup(a,'abort_upload',(r->>'id')::uuid);
 perform test.ok('failed readiness marks unlinked upload for cleanup',p->>'path' is not null and exists(select 1 from media_assets where id=(r->>'id')::uuid and state='deleting'));
 perform public.pilgrimage_v2_cleanup(a,'removed',(r->>'id')::uuid);
 p=jsonb_build_object('request_id',(r->>'request_id')::uuid,'size_bytes',100,'sha256',repeat('a',64));
 r=public.pilgrimage_v2(a,'media_reserve',p);
 perform test.ok('same request can retry after actual cleanup',(r->>'id')::uuid<>asset1);
 asset1=(r->>'id')::uuid; perform public.pilgrimage_v2(a,'media_ready',r);
 p=jsonb_build_object('scene_id','test-scene','fix',test.fix(),'media_id',asset1,'visibility','public');
 r=public.pilgrimage_v2(a,'publish_recreation',p); recreation=(r->>'id')::uuid;
 p=public.pilgrimage_v2_cleanup(a,'abort_upload',asset1);
 perform test.ok('failed parallel upload cannot remove linked photo',(p->>'linked')::boolean and (select state='ready' from media_assets where id=asset1));
 perform test.ok('recreation also certifies visit',(select count(*) from content where user_id=a and location_id='test-place' and kind='visit')=1);
 perform public.pilgrimage_v2(b,'like',jsonb_build_object('id',recreation,'enabled',true));
 perform public.pilgrimage_v2(b,'report',jsonb_build_object('id',recreation,'reason','版权问题'));
 asset2=test.asset(a);
 r=public.pilgrimage_v2(a,'publish_recreation',jsonb_build_object('scene_id','test-scene','media_id',asset2));
 perform test.ok('remote replacement keeps one recreation',(select count(*) from content where user_id=a and kind='recreation')=1);
 perform test.ok('replacement clears old likes',not exists(select 1 from likes where content_id=recreation));
 perform test.ok('old report remains version bound',exists(select 1 from reports where target_id=recreation and target_version=1 and snapshot->>'media_id'=asset1::text));
 perform test.ok('replacement retires old media',(select state='deleting' from media_assets where id=asset1));
 perform public.pilgrimage_v2_cleanup(a,'removed',asset1);
 perform public.pilgrimage_v2(admin,'admin_hide',jsonb_build_object('id',recreation,'hidden',true));
 perform test.reject('cannot self-restore hidden content',format('select public.pilgrimage_v2(%L,''update_content'',%L)',a,jsonb_build_object('id',recreation,'body','修改')::text),'隐藏');
 perform test.reject('cannot replace hidden recreation',format('select public.pilgrimage_v2(%L,''publish_recreation'',%L)',a,jsonb_build_object('scene_id','test-scene','media_id',test.asset(a))::text),'隐藏');
 perform test.ok('hidden entry still manageable by author',jsonb_array_length(public.pilgrimage_v2(a,'content','{"mine":true,"kind":"recreation"}'))=1);
 perform test.ok('profile hides hidden recreation even when self-viewed',
  (public.pilgrimage_v2(a,'profile',jsonb_build_object('id',a))->>'recreation_count')::int=0
  and jsonb_array_length(public.pilgrimage_v2(a,'profile',jsonb_build_object('id',a))->'recreations')=0);
 perform public.pilgrimage_v2(a,'make_private',jsonb_build_object('id',recreation));
 perform test.reject('admin cannot read newly private media',format('select public.pilgrimage_v2(%L,''media'',%L)',admin,jsonb_build_object('id',asset2)::text),'无权');

 -- RLS direct table checks
 perform set_config('request.jwt.claim.sub',b::text,true);
 set local role authenticated;
 select jsonb_build_object('count',count(*)) into r from v2.content where id=recreation;
 reset role;
 perform test.ok('RLS blocks direct private content read',(r->>'count')::int=0);
 perform set_config('request.jwt.claim.sub',admin::text,true);
 set local role authenticated;
 select jsonb_build_object('count',count(*)) into r from v2.media_assets where id=asset2;
 reset role;
 perform test.ok('RLS blocks admin direct private media read',(r->>'count')::int=0);

 -- Personal library sync RPC as authenticated user
 perform set_config('request.jwt.claim.sub',a::text,true);
 set local role authenticated;
 r=public.personal_library_sync('music_favorites',0,'{"songs":[{"id":"test-song","added_at":1700000000}],"releases":[]}'::jsonb,gen_random_uuid());
 reset role;
 perform test.ok('personal_library_sync increments revision',(r->>'revision')::bigint=1 and (r->>'applied')::boolean);
 perform set_config('request.jwt.claim.sub',a::text,true);
 set local role authenticated;
 r=public.personal_library_state();
 reset role;
 perform test.ok('personal_library_state reads synced payload',(r->'music_favorites'->>'revision')::bigint=1);

 -- Disabled user rules
 perform public.pilgrimage_v2(admin,'admin_status',jsonb_build_object('id',a,'disabled',true));
 perform test.reject('disabled user cannot edit',format('select public.pilgrimage_v2(%L,''update_content'',%L)',a,jsonb_build_object('id',message,'body','编辑')::text),'账号暂不能');
 perform public.pilgrimage_v2(a,'favorite','{"location_id":"test-place","enabled":false}');
 perform test.ok('disabled user can manage favorites',not exists(select 1 from favorites where user_id=a));
 perform public.pilgrimage_v2(admin,'admin_status',jsonb_build_object('id',a,'disabled',false));

 -- Account deletion flow
 perform public.pilgrimage_v2(a,'account_begin');
 perform test.reject('deleting account cannot write',format('select public.pilgrimage_v2(%L,''favorite'',''{"location_id":"test-place","enabled":true}'')',a),'登录');
 perform public.pilgrimage_v2(a,'account_begin');
 perform public.pilgrimage_v2_cleanup(a,'account_finalize');
 perform test.ok('only anonymous message remains',exists(select 1 from content where id=message and user_id is null) and not exists(select 1 from content where user_id=a));
 perform test.ok('deleting status survives cleanup for retry',(select status='deleting' from profiles where id=a));
 delete from auth.users where id=a;
 perform test.ok('Auth final delete has no blocking foreign keys',not exists(select 1 from profiles where id=a));
 perform test.ok('late upload compensation identifies deleted reservation',(public.pilgrimage_v2_cleanup(a,'abort_upload',asset2)->>'missing')::boolean);
end$$;
rollback;
