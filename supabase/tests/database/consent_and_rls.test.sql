-- Row-level security and consent tests for the initial schema (PAD-17, ADR-012).
-- Run with: supabase test db
--
-- Cast: Alice records matches; Bob and Dan are in her group; Cara is an outsider.

begin;
create extension if not exists pgtap with schema extensions;

select plan(76);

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

-- ---------------------------------------------------------------------------
-- Structure
-- ---------------------------------------------------------------------------

select is_empty(
  $$ select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
     where n.nspname = 'public' and c.relkind in ('r', 'p') and not c.relrowsecurity $$,
  'row-level security is on for every table in public'
);

select is_empty(
  $$ select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace
     where n.nspname = 'public' and c.relkind in ('r', 'p', 'v', 'm')
       and has_table_privilege('anon', c.oid, 'SELECT,INSERT,UPDATE,DELETE') $$,
  'signed-out users have no table privileges'
);

-- ---------------------------------------------------------------------------
-- Sign-up creates profiles
-- ---------------------------------------------------------------------------

insert into auth.users (id, email, raw_user_meta_data) values
  ('11111111-1111-4111-8111-111111111111', 'alice@test.local', '{"full_name": "Alice"}'),
  ('22222222-2222-4222-8222-222222222222', 'bob@test.local', '{"name": "Bob"}'),
  ('33333333-3333-4333-8333-333333333333', 'cara@test.local', null),
  ('44444444-4444-4444-8444-444444444444', 'dan@test.local', '{"full_name": "   "}');

select results_eq(
  $$ select display_name from public.profiles order by id $$,
  $$ values ('Alice'), ('Bob'), ('New player'), ('New player') $$,
  'signing up creates a profile, with a fallback name when none is given'
);

-- ---------------------------------------------------------------------------
-- Groups
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select lives_ok(
  $$ insert into public.groups (id, name, created_by)
     values ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'Tuesday four', '11111111-1111-4111-8111-111111111111') $$,
  'a user can create a group'
);

select results_eq(
  $$ select role from public.group_members
     where group_id = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' and user_id = '11111111-1111-4111-8111-111111111111' $$,
  $$ values ('admin') $$,
  'the creator becomes the group admin'
);

select throws_ok(
  $$ insert into public.groups (name, created_by) values ('Fake', '22222222-2222-4222-8222-222222222222') $$,
  '42501', null,
  'a user cannot create a group in someone else''s name'
);

reset role;
insert into public.group_members (group_id, user_id) values
  ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '22222222-2222-4222-8222-222222222222'),
  ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '44444444-4444-4444-8444-444444444444');

-- ---------------------------------------------------------------------------
-- Sessions
-- ---------------------------------------------------------------------------

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select lives_ok(
  $$ insert into public.sessions (id, group_id, title, starts_at, time_zone, recurrence_rule, created_by)
     values ('dddddddd-dddd-4ddd-8ddd-dddddddddddd', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'Tuesday night',
             '2026-12-15 19:00+00', 'Europe/London', 'FREQ=WEEKLY;BYDAY=TU', '44444444-4444-4444-8444-444444444444') $$,
  'a member can schedule a weekly session'
);

select throws_ok(
  $$ insert into public.sessions (group_id, title, starts_at, time_zone, created_by)
     values ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', 'Bad zone', now(), 'Mars/Olympus', '44444444-4444-4444-8444-444444444444') $$,
  '22023', null,
  'an unknown time zone is rejected'
);

-- ---------------------------------------------------------------------------
-- Recording a doubles match with four Player X slots
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select lives_ok(
  $$ insert into public.matches (id, group_id, session_id, recorded_by, format, played_at)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
             'dddddddd-dddd-4ddd-8ddd-dddddddddddd', '11111111-1111-4111-8111-111111111111',
             'doubles', '2026-12-15 19:30+00') $$,
  'a member can record a match in their group'
);

select lives_ok(
  $$ insert into public.match_slots (match_id, slot_number, team) values
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 1, 1), ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2, 1),
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 3, 2), ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 4, 2) $$,
  'the recorder adds four unclaimed slots'
);

select throws_ok(
  $$ update public.match_slots set user_id = '22222222-2222-4222-8222-222222222222'
     where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 4 $$,
  '42501', null,
  'once a slot exists, only a claim can put a person into it'
);

select lives_ok(
  $$ insert into public.recorder_slot_labels (match_id, slot_number, recorder_id, label)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 3, '11111111-1111-4111-8111-111111111111', 'Dave from work') $$,
  'the recorder can keep a private label for a Player X'
);

-- Personal singles match with no group.
select lives_ok(
  $$ insert into public.matches (id, recorded_by, format, played_at)
     values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', '11111111-1111-4111-8111-111111111111', 'singles', '2026-12-16 18:00+00') $$,
  'a user can record a personal match with no group'
);

select lives_ok(
  $$ insert into public.match_slots (match_id, slot_number, team) values
       ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 1, 1), ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 2, 2) $$,
  'a singles match gets one slot per side'
);

select throws_ok(
  $$ insert into public.match_slots (match_id, slot_number, team) values ('cccccccc-cccc-4ccc-8ccc-cccccccccccc', 3, 1) $$,
  '23514', null,
  'a singles match cannot have two players on one side'
);

select throws_ok(
  $$ update public.matches set score_status = 'agreed' where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' $$,
  '42501', null,
  'clients cannot set the score status'
);

select throws_ok(
  $$ update public.matches set format = 'singles' where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' $$,
  '42501', null,
  'a match format cannot change after recording'
);

-- ---------------------------------------------------------------------------
-- Claiming a slot
-- ---------------------------------------------------------------------------

select isnt(
  set_config('test.token', public.create_slot_claim('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2::smallint), true),
  null,
  'the recorder can create an invite for a Player X slot'
);

select throws_ok(
  $$ select count(*) from public.slot_claims $$,
  '42501', null,
  'invite tokens are not readable through the API'
);

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select throws_ok(
  $$ select public.create_slot_claim('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 3::smallint) $$,
  '42501', null,
  'only the recorder can invite players'
);

select throws_ok(
  $$ update public.match_slots set user_id = '44444444-4444-4444-8444-444444444444'
     where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 3 $$,
  '42501', null,
  'a member cannot claim a slot without an invite'
);

select throws_ok(
  $$ insert into public.match_slots (match_id, slot_number, team) values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 1, 1) $$,
  '42501', null,
  'only the recorder can add slots'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select results_eq(
  $$ select * from public.redeem_slot_claim(current_setting('test.token')) $$,
  $$ values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'::uuid, 2::smallint) $$,
  'the invited person can claim their slot'
);

select throws_ok(
  $$ select * from public.redeem_slot_claim(current_setting('test.token')) $$,
  'P0002', null,
  'an invite works only once'
);

select throws_ok(
  $$ select * from public.redeem_slot_claim('not-a-real-token') $$,
  'P0002', null,
  'a made-up invite is rejected'
);

-- ---------------------------------------------------------------------------
-- Stats and the consent rule
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select lives_ok(
  $$ insert into public.match_slot_stats (match_id, slot_number, stats) values
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2, '{"split_time_pct": 31}'),
       ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 3, '{"split_time_pct": 44}') $$,
  'the recorder stores stats for a claimed slot and a Player X slot'
);

select is(
  (select count(*) from public.match_slot_stats where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  2::bigint,
  'the recorder sees stats for every slot they recorded'
);

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select is(
  (select count(*) from public.matches where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  1::bigint,
  'a group member sees the match'
);

select is(
  (select count(*) from public.match_slots
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and user_id is null),
  3::bigint,
  'a group member sees three Player X slots with no identity'
);

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 3),
  0::bigint,
  'ACCEPTANCE: a group member cannot read an unclaimed player''s stats'
);

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  0::bigint,
  'a group member cannot read a claimed player''s stats before they opt in'
);

select is(
  (select count(*) from public.recorder_slot_labels),
  0::bigint,
  'only the recorder sees their private labels'
);

select is(
  (select count(*) from public.profiles),
  3::bigint,
  'a member sees profiles of their group only'
);

select is(
  (select count(*) from public.matches where id = 'cccccccc-cccc-4ccc-8ccc-cccccccccccc'),
  0::bigint,
  'a personal match is hidden from the recorder''s group'
);

select throws_ok(
  $$ insert into public.match_slot_stats (match_id, slot_number, stats)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 4, '{}') $$,
  '42501', null,
  'only the recorder can write stats'
);

select is_empty(
  $$ update public.group_members set share_stats = true
     where user_id = '22222222-2222-4222-8222-222222222222' returning 1 $$,
  'a member cannot change someone else''s sharing setting'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  1::bigint,
  'a player sees their own stats'
);

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 3),
  0::bigint,
  'ACCEPTANCE: a player in the same match cannot read an unclaimed player''s stats'
);

select throws_ok(
  $$ update public.group_members set role = 'admin'
     where user_id = '22222222-2222-4222-8222-222222222222' $$,
  '42501', null,
  'a member cannot make themselves admin'
);

select lives_ok(
  $$ update public.group_members set share_stats = true
     where group_id = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa' and user_id = '22222222-2222-4222-8222-222222222222' $$,
  'a member can opt in to sharing their stats with the group'
);

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  1::bigint,
  'once a player opts in, the group sees their stats'
);

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 3),
  0::bigint,
  'ACCEPTANCE: the unclaimed player''s stats stay private to the recorder'
);

-- ---------------------------------------------------------------------------
-- Outsider
-- ---------------------------------------------------------------------------

select pg_temp.act_as('33333333-3333-4333-8333-333333333333');

select is((select count(*) from public.groups), 0::bigint, 'an outsider sees no groups');
select is((select count(*) from public.sessions), 0::bigint, 'an outsider sees no sessions');
select is((select count(*) from public.matches), 0::bigint, 'an outsider sees no matches');
select is((select count(*) from public.match_slots), 0::bigint, 'an outsider sees no slots');
select is((select count(*) from public.match_slot_stats), 0::bigint,
  'ACCEPTANCE: an outsider cannot read any stats');
select is((select count(*) from public.profiles), 1::bigint, 'an outsider sees only their own profile');

select throws_ok(
  $$ insert into public.matches (group_id, recorded_by, format, played_at)
     values ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa', '33333333-3333-4333-8333-333333333333', 'doubles', now()) $$,
  '42501', null,
  'an outsider cannot record a match in a group'
);

-- ---------------------------------------------------------------------------
-- Scores: append-only, conflicts flagged
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select lives_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '11111111-1111-4111-8111-111111111111', '{6,6}', '{4,3}') $$,
  'the recorder can submit a score'
);

select is(
  (select score_status from public.matches where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  'single',
  'one submission leaves the score unconfirmed'
);

select throws_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '11111111-1111-4111-8111-111111111111', '{6,6}', '{4}') $$,
  '23514', null,
  'a score with mismatched sets is rejected'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select lives_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '22222222-2222-4222-8222-222222222222', '{6,6}', '{4,3}') $$,
  'a player can submit a score'
);

select is(
  (select score_status from public.matches where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  'agreed',
  'matching submissions agree'
);

select lives_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '22222222-2222-4222-8222-222222222222', '{6,3,10}', '{4,6,8}') $$,
  'a player can submit a different score'
);

select is(
  (select score_status from public.matches where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  'disputed',
  'ACCEPTANCE: conflicting scores flag the match'
);

select is(
  (select count(*) from public.score_entries where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  3::bigint,
  'ACCEPTANCE: no submission is overwritten'
);

select throws_ok(
  $$ update public.score_entries set team1_games = '{6,6}' $$,
  '42501', null,
  'score entries cannot be edited'
);

select throws_ok(
  $$ delete from public.score_entries $$,
  '42501', null,
  'score entries cannot be deleted'
);

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select lives_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '11111111-1111-4111-8111-111111111111', '{6,3,10}', '{4,6,8}') $$,
  'the recorder can confirm the corrected score'
);

select is(
  (select score_status from public.matches where id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  'agreed',
  'the dispute clears when the players submit the same score'
);

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select throws_ok(
  $$ insert into public.score_entries (match_id, submitted_by, team1_games, team2_games)
     values ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', '44444444-4444-4444-8444-444444444444', '{6}', '{0}') $$,
  '42501', null,
  'a member who did not play cannot submit a score'
);

-- ---------------------------------------------------------------------------
-- Leaving a match
-- ---------------------------------------------------------------------------

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select lives_ok(
  $$ select public.leave_match_slot('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2::smallint) $$,
  'a player can remove themselves from a match'
);

select throws_ok(
  $$ select public.leave_match_slot('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2::smallint) $$,
  'P0002', null,
  'a person cannot leave a slot they do not hold'
);

select pg_temp.act_as('44444444-4444-4444-8444-444444444444');

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  0::bigint,
  'after leaving, their stats are no longer shared'
);

select is(
  (select count(*) from public.match_slots
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2 and user_id is null),
  1::bigint,
  'the slot is Player X again'
);

select is(
  (select count(*) from public.score_entries where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  4::bigint,
  'the score stays after a player leaves'
);

-- ---------------------------------------------------------------------------
-- Account deletion
-- ---------------------------------------------------------------------------

select pg_temp.act_as('11111111-1111-4111-8111-111111111111');

select isnt(
  set_config('test.token', public.create_slot_claim('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 2::smallint), true),
  null,
  'the recorder can invite the same slot again'
);

select pg_temp.act_as('22222222-2222-4222-8222-222222222222');

select lives_ok(
  $$ select * from public.redeem_slot_claim(current_setting('test.token')) $$,
  'the player can claim it again'
);

reset role;
delete from auth.users where id = '22222222-2222-4222-8222-222222222222';

select is(
  (select count(*) from public.profiles where id = '22222222-2222-4222-8222-222222222222'),
  0::bigint,
  'deleting an account deletes the profile'
);

select is(
  (select user_id from public.match_slots
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  null::uuid,
  'their slot goes back to Player X'
);

select is(
  (select count(*) from public.match_slot_stats
   where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 2),
  0::bigint,
  'their stats are deleted'
);

select is(
  (select count(*) from public.score_entries where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb'),
  4::bigint,
  'the match score stays'
);

-- ---------------------------------------------------------------------------
-- Retention
-- ---------------------------------------------------------------------------

update public.match_slot_stats set created_at = now() - interval '91 days'
where match_id = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb' and slot_number = 3;

select is(
  private.purge_unclaimed_slot_stats(),
  1::bigint,
  'unclaimed stats older than 90 days are purged'
);

-- ---------------------------------------------------------------------------
-- Signed out
-- ---------------------------------------------------------------------------

set local role anon;

select throws_ok(
  $$ select count(*) from public.matches $$,
  '42501', null,
  'signed-out requests cannot read matches'
);

select throws_ok(
  $$ select public.create_slot_claim('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb', 1::smallint) $$,
  '42501', null,
  'signed-out requests cannot call the claim functions'
);

reset role;

select * from finish();
rollback;
