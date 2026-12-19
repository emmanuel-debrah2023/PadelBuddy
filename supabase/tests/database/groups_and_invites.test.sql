-- Group invites and naming group members in matches (PAD-12, ADR-012 amendment).
-- Cast: Alice creates a group; Bob joins with a code; Cara is an outsider.

begin;
create extension if not exists pgtap with schema extensions;

select plan(24);

create function pg_temp.act_as(p_user uuid)
returns void
language plpgsql
as $$
begin
  perform set_config('role', 'authenticated', true);
  perform set_config('request.jwt.claims',
    json_build_object('sub', p_user, 'role', 'authenticated')::text, true);
end;
$$;

insert into auth.users (id, email, raw_user_meta_data) values
  ('11111111-1111-4111-8111-111111111111', 'alice@test.local', '{"full_name": "Alice"}'),
  ('22222222-2222-4222-8222-222222222222', 'bob@test.local', '{"full_name": "Bob"}'),
  ('33333333-3333-4333-8333-333333333333', 'cara@test.local', '{"full_name": "Cara"}');

-- ---------------------------------------------------------------------------
-- Invites
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');
insert into public.groups (id, name, created_by)
values ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'Tuesday four', '11111111-1111-4111-8111-111111111111');

select matches(
  set_config('test.code', public.create_group_invite('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'), true),
  '^[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$',
  'a member gets a readable XXXX-XXXX code'
);

select throws_ok(
  $$ select count(*) from public.group_invites $$,
  '42501', null,
  'invite codes are not readable through the API'
);

select pg_temp.act_as('33333333-3333-4333-8333-333333333333');

select throws_ok(
  $$ select public.create_group_invite('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa') $$,
  '42501', null,
  'an outsider cannot create an invite'
);

select is(
  (select count(*) from public.groups),
  0::bigint,
  'an outsider cannot see the group before joining'
);

select throws_ok(
  $$ select public.join_group('ABCD-EFGH') $$,
  'P0002', null,
  'a made-up code is rejected'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select is(
  public.join_group(lower(replace(current_setting('test.code'), '-', ' '))),
  'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'::uuid,
  'the code works typed in lower case with a space'
);

select is(
  (select role from public.group_members
   where group_id = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' and user_id = '22222222-2222-4222-8222-222222222222'),
  'member',
  'joining makes you a member, not an admin'
);

select lives_ok(
  $$ select public.join_group(current_setting('test.code')) $$,
  'joining a group you are already in is harmless'
);

select is(
  (select count(*) from public.group_members where group_id = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'),
  2::bigint,
  'the group has two members'
);

select is(
  (select count(*) from public.profiles),
  2::bigint,
  'a new member sees the other members'' profiles'
);

reset role;
select is(
  (select uses from public.group_invites),
  1,
  'joining again did not use up the code'
);

update public.group_invites set uses = max_uses;
select pg_temp.act_as('33333333-3333-4333-8333-333333333333');
select throws_ok(
  $$ select public.join_group(current_setting('test.code')) $$,
  'P0002', null,
  'a used-up code is rejected'
);

reset role;
update public.group_invites set uses = 0, expires_at = now() - interval '1 minute';
select pg_temp.act_as('33333333-3333-4333-8333-333333333333');
select throws_ok(
  $$ select public.join_group(current_setting('test.code')) $$,
  'P0002', null,
  'an expired code is rejected'
);

-- ---------------------------------------------------------------------------
-- Naming players
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');
insert into public.matches (id, group_id, recorded_by, format, played_at)
values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
        '11111111-1111-4111-8111-111111111111', 'doubles', now());

select lives_ok(
  $$ insert into public.match_slots (match_id, slot_number, team, user_id) values
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 1, 1, '11111111-1111-4111-8111-111111111111'),
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2, 1, '22222222-2222-4222-8222-222222222222'),
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 3, 2, null) $$,
  'the recorder can name themselves, a group member and a Player X'
);

select throws_ok(
  $$ insert into public.match_slots (match_id, slot_number, team, user_id)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 4, 2, '33333333-3333-4333-8333-333333333333') $$,
  '42501', null,
  'the recorder cannot name someone outside the group'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select throws_ok(
  $$ insert into public.match_slots (match_id, slot_number, team, user_id)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 4, 2, '22222222-2222-4222-8222-222222222222') $$,
  '42501', null,
  'only the recorder can add slots'
);

select lives_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '22222222-2222-4222-8222-222222222222', '{6,6}', '{3,4}') $$,
  'a named member can submit the score'
);

select is(
  (select count(*) from public.match_slot_stats),
  0::bigint,
  'naming does not share anyone''s stats'
);

select lives_ok(
  $$ select public.leave_match_slot('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2::smallint) $$,
  'a named member can remove themselves'
);

select is(
  (select user_id from public.match_slots
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  null::uuid,
  'their slot goes back to Player X'
);

-- A personal match with no group.
select pg_temp.act_as('33333333-3333-4333-8333-333333333333');
insert into public.matches (id, recorded_by, format, played_at)
values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', '33333333-3333-4333-8333-333333333333', 'singles', now());

select lives_ok(
  $$ insert into public.match_slots (match_id, slot_number, team, user_id)
     values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 1, 1, '33333333-3333-4333-8333-333333333333') $$,
  'a recorder can name themselves in a personal match'
);

select throws_ok(
  $$ insert into public.match_slots (match_id, slot_number, team, user_id)
     values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 2, 2, '22222222-2222-4222-8222-222222222222') $$,
  '42501', null,
  'nobody else can be named in a personal match'
);

-- ---------------------------------------------------------------------------
-- Signed out
-- ---------------------------------------------------------------------------

reset role;
set local role anon;

select throws_ok(
  $$ select public.join_group('ABCD-EFGH') $$,
  '42501', null,
  'signed-out requests cannot join groups'
);

select throws_ok(
  $$ select public.create_group_invite('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa') $$,
  '42501', null,
  'signed-out requests cannot create invites'
);

reset role;

select * from finish();
rollback;
