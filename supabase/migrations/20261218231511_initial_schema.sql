-- PadelBuddy initial schema (PAD-17)
--
-- Profiles, groups, recurring sessions, matches with claimable slots, private
-- recorder labels, per-slot stats, append-only score entries, ratings and
-- claim invites. Enforces ADR-012: a slot is "Player X" until the person claims
-- it, and an unclaimed slot's stats are visible to the recorder only.
--
-- Conventions
-- * Row-level security is on for every table in public. Grants are explicit and
--   minimal: anon gets nothing, authenticated gets only the columns it may write.
--   Row-level security cannot hide columns, so anything private lives in its own
--   table (recorder_slot_labels, match_slot_stats).
-- * Security definer helpers live in the unexposed private schema, with
--   search_path = '' and fully qualified names.
-- * Primary keys are uuids the client may generate, so rows created offline keep
--   their id when they sync (ADR-010). Clients should create rows with
--   insert ... on conflict do nothing, so a retried upload is harmless.
-- * Timestamps are timestamptz. updated_at is maintained by trigger.

-- ---------------------------------------------------------------------------
-- Schemas and default privileges
-- ---------------------------------------------------------------------------

create schema if not exists private;
revoke all on schema private from public;
grant usage on schema private to authenticated, service_role;

-- Objects created by later migrations are not exposed to API roles unless a
-- migration grants them explicitly.
alter default privileges for role postgres in schema public
  revoke all on tables from anon, authenticated;
alter default privileges for role postgres in schema public
  revoke all on sequences from anon, authenticated;
alter default privileges for role postgres in schema public
  revoke execute on functions from public, anon, authenticated;
alter default privileges for role postgres in schema private
  revoke execute on functions from public;

-- ---------------------------------------------------------------------------
-- Functions used by table definitions
-- ---------------------------------------------------------------------------

create function private.set_updated_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.updated_at := now();
  return new;
end;
$$;

-- Each array holds games per set for one team, e.g. {6,3,10} and {4,6,8}.
-- Up to five sets; 0..99 allows a match tiebreak played to 10 or more.
create function private.score_sets_valid(p_team1 smallint[], p_team2 smallint[])
returns boolean
language sql
immutable
set search_path = ''
as $$
  select cardinality(p_team1) between 1 and 5
     and cardinality(p_team1) = cardinality(p_team2)
     and array_ndims(p_team1) = 1
     and array_ndims(p_team2) = 1
     and not exists (
       select 1
       from unnest(p_team1 || p_team2) as g (games)
       where g.games is null or g.games not between 0 and 99
     );
$$;

-- ---------------------------------------------------------------------------
-- Tables
-- ---------------------------------------------------------------------------

create table public.profiles (
  id uuid primary key references auth.users (id) on delete cascade,
  display_name text not null
    constraint profiles_display_name_length check (char_length(btrim(display_name)) between 1 and 50),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
comment on table public.profiles is
  'One row per signed-up user, created by trigger. Holds a display name and nothing else about the person.';

create table public.groups (
  id uuid primary key default gen_random_uuid(),
  name text not null
    constraint groups_name_length check (char_length(btrim(name)) between 1 and 80),
  created_by uuid references public.profiles (id) on delete set null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);
comment on table public.groups is 'A set of people who play together, e.g. a Tuesday-night four.';
create index groups_created_by_idx on public.groups (created_by);

create table public.group_members (
  group_id uuid not null references public.groups (id) on delete cascade,
  user_id uuid not null references public.profiles (id) on delete cascade,
  role text not null default 'member'
    constraint group_members_role_check check (role in ('admin', 'member')),
  share_stats boolean not null default false,
  joined_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (group_id, user_id)
);
comment on column public.group_members.share_stats is
  'Opt-in: when true, this member''s stats from the group''s matches are visible to the group.';
create index group_members_user_id_idx on public.group_members (user_id);

create table public.sessions (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups (id) on delete cascade,
  title text not null
    constraint sessions_title_length check (char_length(btrim(title)) between 1 and 80),
  starts_at timestamptz not null,
  duration_minutes smallint not null default 90
    constraint sessions_duration_check check (duration_minutes between 15 and 480),
  time_zone text not null
    constraint sessions_time_zone_length check (char_length(time_zone) between 1 and 64),
  recurrence_rule text
    constraint sessions_recurrence_rule_format check (
      recurrence_rule is null
      or recurrence_rule ~ '^FREQ=(DAILY|WEEKLY|MONTHLY)(;[A-Z]+=[A-Za-z0-9,+-]+)*$'
    ),
  created_by uuid references public.profiles (id) on delete set null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);
comment on table public.sessions is
  'A planned session, one-off or recurring. recurrence_rule is an RFC 5545 RRULE; time_zone is an IANA name so a weekly slot keeps its local time across clock changes.';
create index sessions_group_id_idx on public.sessions (group_id);
create index sessions_created_by_idx on public.sessions (created_by);

create table public.matches (
  id uuid primary key default gen_random_uuid(),
  group_id uuid references public.groups (id) on delete cascade,
  session_id uuid references public.sessions (id) on delete set null,
  recorded_by uuid references public.profiles (id) on delete set null,
  format text not null
    constraint matches_format_check check (format in ('singles', 'doubles')),
  played_at timestamptz not null,
  score_status text not null default 'none'
    constraint matches_score_status_check check (score_status in ('none', 'single', 'agreed', 'disputed')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz,
  constraint matches_session_needs_group check (session_id is null or group_id is not null)
);
comment on table public.matches is
  'A played match. group_id is null for a personal match. score_status is maintained by the server from score_entries.';
create index matches_group_id_played_at_idx on public.matches (group_id, played_at desc);
create index matches_recorded_by_played_at_idx on public.matches (recorded_by, played_at desc);
create index matches_session_id_idx on public.matches (session_id);

create table public.match_slots (
  match_id uuid not null references public.matches (id) on delete cascade,
  slot_number smallint not null
    constraint match_slots_slot_number_check check (slot_number between 1 and 4),
  team smallint not null
    constraint match_slots_team_check check (team in (1, 2)),
  user_id uuid references public.profiles (id) on delete set null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (match_id, slot_number)
);
comment on table public.match_slots is
  'One row per player position. user_id is null for "Player X" (ADR-012) and is only set by redeeming a claim invite.';
-- A person holds at most one slot per match. Leading with user_id also serves
-- "my matches" lookups and the foreign key.
create unique index match_slots_user_id_match_id_key
  on public.match_slots (user_id, match_id)
  where user_id is not null;

create table public.recorder_slot_labels (
  match_id uuid not null,
  slot_number smallint not null,
  recorder_id uuid not null references public.profiles (id) on delete cascade,
  label text not null
    constraint recorder_slot_labels_label_length check (char_length(btrim(label)) between 1 and 50),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (match_id, slot_number),
  foreign key (match_id, slot_number) references public.match_slots (match_id, slot_number) on delete cascade
);
comment on table public.recorder_slot_labels is
  'The recorder''s own name for a slot ("Dave from work"). Visible to the recorder only.';
create index recorder_slot_labels_recorder_id_idx on public.recorder_slot_labels (recorder_id);

create table public.match_slot_stats (
  match_id uuid not null,
  slot_number smallint not null,
  schema_version smallint not null default 1
    constraint match_slot_stats_schema_version_check check (schema_version > 0),
  stats jsonb not null default '{}'::jsonb
    constraint match_slot_stats_stats_is_object check (jsonb_typeof(stats) = 'object'),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  primary key (match_id, slot_number),
  foreign key (match_id, slot_number) references public.match_slots (match_id, slot_number) on delete cascade
);
comment on table public.match_slot_stats is
  'Stats produced on the recorder''s phone for one slot. Versioned JSON until the ML outputs settle. Who can read it: see private.can_read_slot_stats.';
create index match_slot_stats_created_at_idx on public.match_slot_stats (created_at);

create table public.score_entries (
  id uuid primary key default gen_random_uuid(),
  match_id uuid not null references public.matches (id) on delete cascade,
  submitted_by uuid references public.profiles (id) on delete set null,
  team1_games smallint[] not null,
  team2_games smallint[] not null,
  created_at timestamptz not null default clock_timestamp(),
  constraint score_entries_sets_valid check (private.score_sets_valid(team1_games, team2_games))
);
comment on table public.score_entries is
  'Append-only. Each submission is kept; conflicting submissions mark the match disputed instead of overwriting (ADR-010).';
create index score_entries_match_id_submitted_by_idx
  on public.score_entries (match_id, submitted_by, created_at desc);
create index score_entries_submitted_by_idx on public.score_entries (submitted_by);

create table public.ratings (
  group_id uuid not null references public.groups (id) on delete cascade,
  user_id uuid not null references public.profiles (id) on delete cascade,
  format text not null
    constraint ratings_format_check check (format in ('singles', 'doubles')),
  rating_system text not null,
  rating double precision not null,
  uncertainty double precision not null
    constraint ratings_uncertainty_check check (uncertainty >= 0),
  matches_played integer not null default 0
    constraint ratings_matches_played_check check (matches_played >= 0),
  updated_at timestamptz not null default now(),
  primary key (group_id, user_id, format)
);
comment on table public.ratings is
  'Official ratings, written only by the server (ADR-010). The algorithm is still open (ADR-009).';
create index ratings_user_id_idx on public.ratings (user_id);

create table public.slot_claims (
  id uuid primary key default gen_random_uuid(),
  match_id uuid not null,
  slot_number smallint not null,
  token_hash text not null
    constraint slot_claims_token_hash_key unique,
  created_by uuid references public.profiles (id) on delete set null,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null,
  redeemed_by uuid references public.profiles (id) on delete set null,
  redeemed_at timestamptz,
  foreign key (match_id, slot_number) references public.match_slots (match_id, slot_number) on delete cascade
);
comment on table public.slot_claims is
  'Invites to claim a slot. Only a SHA-256 hash of the token is stored. Used through create_slot_claim and redeem_slot_claim only.';
create unique index slot_claims_one_open_per_slot
  on public.slot_claims (match_id, slot_number)
  where redeemed_at is null;
create index slot_claims_created_by_idx on public.slot_claims (created_by);
create index slot_claims_redeemed_by_idx on public.slot_claims (redeemed_by);

-- ---------------------------------------------------------------------------
-- Row-level security helpers (security definer, so policies can look across
-- tables without recursing through each other's policies)
-- ---------------------------------------------------------------------------

create function private.is_group_member(p_group_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.group_members gm
    where gm.group_id = p_group_id
      and gm.user_id = (select auth.uid())
  );
$$;

create function private.is_group_admin(p_group_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.group_members gm
    where gm.group_id = p_group_id
      and gm.user_id = (select auth.uid())
      and gm.role = 'admin'
  );
$$;

create function private.is_match_recorder(p_match_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.matches m
    where m.id = p_match_id
      and m.recorded_by = (select auth.uid())
  );
$$;

create function private.is_match_player(p_match_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.match_slots s
    where s.match_id = p_match_id
      and s.user_id = (select auth.uid())
  );
$$;

-- A match is visible to its recorder, members of its group, and anyone who has
-- claimed a slot in it.
create function private.can_read_match(p_match_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.matches m
    where m.id = p_match_id
      and (
        m.recorded_by = (select auth.uid())
        or (
          m.group_id is not null
          and exists (
            select 1 from public.group_members gm
            where gm.group_id = m.group_id
              and gm.user_id = (select auth.uid())
          )
        )
        or exists (
          select 1 from public.match_slots s
          where s.match_id = m.id
            and s.user_id = (select auth.uid())
        )
      )
  );
$$;

-- The consent rule (ADR-012). Stats for a slot are visible to:
--   * the recorder, always;
--   * the player who claimed the slot;
--   * members of the match's group, only when the slot is claimed and that
--     player has turned on share_stats for the group.
-- An unclaimed slot therefore matches only the first branch.
create function private.can_read_slot_stats(p_match_id uuid, p_slot_number smallint)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1
    from public.match_slots s
    join public.matches m on m.id = s.match_id
    where s.match_id = p_match_id
      and s.slot_number = p_slot_number
      and (
        m.recorded_by = (select auth.uid())
        or s.user_id = (select auth.uid())
        or (
          s.user_id is not null
          and m.group_id is not null
          and exists (
            select 1 from public.group_members sharer
            where sharer.group_id = m.group_id
              and sharer.user_id = s.user_id
              and sharer.share_stats
          )
          and exists (
            select 1 from public.group_members viewer
            where viewer.group_id = m.group_id
              and viewer.user_id = (select auth.uid())
          )
        )
      )
  );
$$;

-- A profile is visible to its owner, people who share a group with them, and
-- people who can see a match they have claimed a slot in.
create function private.can_see_profile(p_profile_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select p_profile_id = (select auth.uid())
    or exists (
      select 1
      from public.group_members mine
      join public.group_members theirs on theirs.group_id = mine.group_id
      where mine.user_id = (select auth.uid())
        and theirs.user_id = p_profile_id
    )
    or exists (
      select 1 from public.match_slots s
      where s.user_id = p_profile_id
        and private.can_read_match(s.match_id)
    );
$$;

create function private.session_in_group(p_session_id uuid, p_group_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1 from public.sessions s
    where s.id = p_session_id
      and s.group_id = p_group_id
  );
$$;

-- ---------------------------------------------------------------------------
-- Triggers
-- ---------------------------------------------------------------------------

-- Create a profile when someone signs up. Apple only sends a name on the first
-- sign-in, and sometimes not at all, hence the fallback.
create function private.handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_name text;
begin
  v_name := left(btrim(coalesce(
    new.raw_user_meta_data ->> 'full_name',
    new.raw_user_meta_data ->> 'name',
    ''
  )), 50);
  if v_name = '' then
    v_name := 'New player';
  end if;
  insert into public.profiles (id, display_name) values (new.id, v_name);
  return new;
end;
$$;

create trigger on_auth_user_created
  after insert on auth.users
  for each row execute function private.handle_new_user();

-- Account deletion removes the person's stats (the privacy model). Runs before
-- the foreign keys turn their slots back into "Player X".
create function private.erase_user_stats()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  delete from public.match_slot_stats st
  using public.match_slots s
  where s.match_id = st.match_id
    and s.slot_number = st.slot_number
    and s.user_id = old.id;
  return old;
end;
$$;

create trigger profiles_erase_user_stats
  before delete on public.profiles
  for each row execute function private.erase_user_stats();

-- The person who creates a group becomes its first admin.
create function private.add_group_creator()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  if new.created_by is not null then
    insert into public.group_members (group_id, user_id, role)
    values (new.id, new.created_by, 'admin');
  end if;
  return null;
end;
$$;

create trigger groups_add_creator
  after insert on public.groups
  for each row execute function private.add_group_creator();

create function private.check_session_time_zone()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  perform now() at time zone new.time_zone;
  return new;
exception
  when invalid_parameter_value then
    raise exception 'unknown time zone: %', new.time_zone using errcode = '22023';
end;
$$;

create trigger sessions_check_time_zone
  before insert or update of time_zone on public.sessions
  for each row execute function private.check_session_time_zone();

-- One player per side in singles, two in doubles (ADR-007). Runs after the
-- row-level security check so it reveals nothing to unauthorised callers. The
-- match row is locked so two concurrent inserts cannot both pass.
create function private.check_slot_capacity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_format text;
  v_per_side integer := 2;
  v_taken integer;
begin
  select m.format into v_format
  from public.matches m
  where m.id = new.match_id
  for update;

  if v_format = 'singles' then
    v_per_side := 1;
  end if;

  select count(*) into v_taken
  from public.match_slots s
  where s.match_id = new.match_id
    and s.team = new.team;

  if v_taken > v_per_side then
    raise exception 'team % is full in a % match', new.team, v_format
      using errcode = '23514';
  end if;
  return null;
end;
$$;

create trigger match_slots_check_capacity
  after insert on public.match_slots
  for each row execute function private.check_slot_capacity();

-- Recompute score_status from the latest entry of each submitter:
--   none: no entries; single: one submitter; agreed: all latest entries match;
--   disputed: they differ. Entries are never overwritten, so a dispute clears
--   only when the players submit matching scores.
create function private.refresh_score_status()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_submitters integer;
  v_distinct integer;
  v_status text;
begin
  -- Serialise per match so concurrent submissions see each other.
  perform 1 from public.matches m where m.id = new.match_id for update;

  select count(*), count(distinct latest.score)
    into v_submitters, v_distinct
  from (
    select distinct on (e.submitted_by)
      e.team1_games::text || '|' || e.team2_games::text as score
    from public.score_entries e
    where e.match_id = new.match_id
    order by e.submitted_by, e.created_at desc, e.id desc
  ) as latest;

  if v_submitters = 0 then
    v_status := 'none';
  elsif v_distinct > 1 then
    v_status := 'disputed';
  elsif v_submitters = 1 then
    v_status := 'single';
  else
    v_status := 'agreed';
  end if;

  update public.matches m
     set score_status = v_status
   where m.id = new.match_id;
  return null;
end;
$$;

create trigger score_entries_refresh_status
  after insert on public.score_entries
  for each row execute function private.refresh_score_status();

create trigger profiles_set_updated_at before update on public.profiles
  for each row execute function private.set_updated_at();
create trigger groups_set_updated_at before update on public.groups
  for each row execute function private.set_updated_at();
create trigger group_members_set_updated_at before update on public.group_members
  for each row execute function private.set_updated_at();
create trigger sessions_set_updated_at before update on public.sessions
  for each row execute function private.set_updated_at();
create trigger matches_set_updated_at before update on public.matches
  for each row execute function private.set_updated_at();
create trigger match_slots_set_updated_at before update on public.match_slots
  for each row execute function private.set_updated_at();
create trigger recorder_slot_labels_set_updated_at before update on public.recorder_slot_labels
  for each row execute function private.set_updated_at();
create trigger match_slot_stats_set_updated_at before update on public.match_slot_stats
  for each row execute function private.set_updated_at();
create trigger ratings_set_updated_at before update on public.ratings
  for each row execute function private.set_updated_at();

-- ---------------------------------------------------------------------------
-- Claim functions (the only way a slot gets a user)
-- ---------------------------------------------------------------------------

-- Called by the recorder. Returns a one-time token to send to the player; only
-- its hash is stored. Issuing a new invite for a slot replaces any open one.
create function public.create_slot_claim(p_match_id uuid, p_slot_number smallint)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_token text;
begin
  if v_uid is null then
    raise exception 'sign in first' using errcode = '42501';
  end if;

  if not exists (
    select 1 from public.matches m
    where m.id = p_match_id and m.recorded_by = v_uid
  ) then
    raise exception 'only the person who recorded this match can invite players to it'
      using errcode = '42501';
  end if;

  perform 1 from public.match_slots s
  where s.match_id = p_match_id
    and s.slot_number = p_slot_number
    and s.user_id is null
  for update;
  if not found then
    raise exception 'that slot does not exist or is already claimed' using errcode = 'P0002';
  end if;

  delete from public.slot_claims c
  where c.match_id = p_match_id
    and c.slot_number = p_slot_number
    and c.redeemed_at is null;

  v_token := replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '');

  insert into public.slot_claims (match_id, slot_number, token_hash, created_by, expires_at)
  values (
    p_match_id,
    p_slot_number,
    encode(sha256(convert_to(v_token, 'UTF8')), 'hex'),
    v_uid,
    now() + interval '14 days'
  );

  return v_token;
end;
$$;
comment on function public.create_slot_claim(uuid, smallint) is
  'Recorder only. Returns a one-time invite token for a Player X slot, valid for 14 days.';

-- Called by the invited person. Claims the slot for the caller.
create function public.redeem_slot_claim(p_token text)
returns table (claimed_match_id uuid, claimed_slot_number smallint)
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_claim_id uuid;
  v_match_id uuid;
  v_slot smallint;
  v_rows integer;
begin
  if v_uid is null then
    raise exception 'sign in first' using errcode = '42501';
  end if;

  select c.id, c.match_id, c.slot_number
    into v_claim_id, v_match_id, v_slot
  from public.slot_claims c
  where c.token_hash = encode(sha256(convert_to(coalesce(p_token, ''), 'UTF8')), 'hex')
    and c.redeemed_at is null
    and c.expires_at > now()
  for update;

  if not found then
    raise exception 'this invite is not valid or has expired' using errcode = 'P0002';
  end if;

  begin
    update public.match_slots s
       set user_id = v_uid
     where s.match_id = v_match_id
       and s.slot_number = v_slot
       and s.user_id is null;
    get diagnostics v_rows = row_count;
  exception
    when unique_violation then
      raise exception 'you already have a slot in this match' using errcode = '23505';
  end;

  if v_rows = 0 then
    raise exception 'this invite is not valid or has expired' using errcode = 'P0002';
  end if;

  update public.slot_claims c
     set redeemed_by = v_uid,
         redeemed_at = now()
   where c.id = v_claim_id;

  claimed_match_id := v_match_id;
  claimed_slot_number := v_slot;
  return next;
end;
$$;
comment on function public.redeem_slot_claim(text) is
  'Claims the slot an invite token points to for the signed-in user.';

-- "Remove me from this match": the slot goes back to Player X and the person's
-- stats stop being shared. The score and the recorder's copy of the stats stay.
create function public.leave_match_slot(p_match_id uuid, p_slot_number smallint)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
begin
  if v_uid is null then
    raise exception 'sign in first' using errcode = '42501';
  end if;

  update public.match_slots s
     set user_id = null
   where s.match_id = p_match_id
     and s.slot_number = p_slot_number
     and s.user_id = v_uid;

  if not found then
    raise exception 'you do not hold that slot' using errcode = 'P0002';
  end if;
end;
$$;
comment on function public.leave_match_slot(uuid, smallint) is
  'Removes the signed-in user from a slot; it becomes Player X again.';

-- Retention: stats for slots still unclaimed after the retention period are
-- deleted. For a scheduled job, not for clients.
create function private.purge_unclaimed_slot_stats(p_older_than interval default interval '90 days')
returns bigint
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_deleted bigint;
begin
  delete from public.match_slot_stats st
  using public.match_slots s
  where s.match_id = st.match_id
    and s.slot_number = st.slot_number
    and s.user_id is null
    and st.created_at < now() - p_older_than;
  get diagnostics v_deleted = row_count;
  return v_deleted;
end;
$$;

-- ---------------------------------------------------------------------------
-- Row-level security policies
-- ---------------------------------------------------------------------------

alter table public.profiles enable row level security;
alter table public.groups enable row level security;
alter table public.group_members enable row level security;
alter table public.sessions enable row level security;
alter table public.matches enable row level security;
alter table public.match_slots enable row level security;
alter table public.recorder_slot_labels enable row level security;
alter table public.match_slot_stats enable row level security;
alter table public.score_entries enable row level security;
alter table public.ratings enable row level security;
alter table public.slot_claims enable row level security;  -- no policies: functions only

-- profiles
create policy "Profiles are visible to their owner and people they play with"
  on public.profiles for select to authenticated
  using (private.can_see_profile(id));

create policy "Users can update their own profile"
  on public.profiles for update to authenticated
  using (id = (select auth.uid()))
  with check (id = (select auth.uid()));

-- groups
create policy "Members can see their groups"
  on public.groups for select to authenticated
  using (created_by = (select auth.uid()) or private.is_group_member(id));

create policy "Users can create groups as themselves"
  on public.groups for insert to authenticated
  with check (created_by = (select auth.uid()));

create policy "Admins can update their groups"
  on public.groups for update to authenticated
  using (private.is_group_admin(id))
  with check (private.is_group_admin(id));

-- group_members (joining comes with PAD-12)
create policy "Members can see who is in their groups"
  on public.group_members for select to authenticated
  using (private.is_group_member(group_id));

create policy "Members can change their own sharing setting"
  on public.group_members for update to authenticated
  using (user_id = (select auth.uid()))
  with check (user_id = (select auth.uid()));

create policy "Members can leave and admins can remove members"
  on public.group_members for delete to authenticated
  using (user_id = (select auth.uid()) or private.is_group_admin(group_id));

-- sessions
create policy "Members can see their group's sessions"
  on public.sessions for select to authenticated
  using (private.is_group_member(group_id));

create policy "Members can create sessions in their groups"
  on public.sessions for insert to authenticated
  with check (created_by = (select auth.uid()) and private.is_group_member(group_id));

create policy "Creators and admins can update sessions"
  on public.sessions for update to authenticated
  using (created_by = (select auth.uid()) or private.is_group_admin(group_id))
  with check (private.is_group_member(group_id));

-- matches
create policy "Recorders, players and group members can see a match"
  on public.matches for select to authenticated
  using (recorded_by = (select auth.uid()) or private.can_read_match(id));

create policy "Users can record matches as themselves"
  on public.matches for insert to authenticated
  with check (
    recorded_by = (select auth.uid())
    and (group_id is null or private.is_group_member(group_id))
    and (session_id is null or private.session_in_group(session_id, group_id))
  );

create policy "Recorders can update their matches"
  on public.matches for update to authenticated
  using (recorded_by = (select auth.uid()))
  with check (
    recorded_by = (select auth.uid())
    and (session_id is null or private.session_in_group(session_id, group_id))
  );

-- match_slots (claiming and leaving go through the functions above)
create policy "Slots are visible with their match"
  on public.match_slots for select to authenticated
  using (private.can_read_match(match_id));

create policy "Recorders can add slots to their matches"
  on public.match_slots for insert to authenticated
  with check (private.is_match_recorder(match_id));

-- recorder_slot_labels
create policy "Recorders can see their own labels"
  on public.recorder_slot_labels for select to authenticated
  using (recorder_id = (select auth.uid()));

create policy "Recorders can label slots in their matches"
  on public.recorder_slot_labels for insert to authenticated
  with check (recorder_id = (select auth.uid()) and private.is_match_recorder(match_id));

create policy "Recorders can rename their labels"
  on public.recorder_slot_labels for update to authenticated
  using (recorder_id = (select auth.uid()))
  with check (recorder_id = (select auth.uid()));

create policy "Recorders can delete their labels"
  on public.recorder_slot_labels for delete to authenticated
  using (recorder_id = (select auth.uid()));

-- match_slot_stats
create policy "Stats follow the consent rule"
  on public.match_slot_stats for select to authenticated
  using (private.can_read_slot_stats(match_id, slot_number));

create policy "Recorders can add stats to their matches"
  on public.match_slot_stats for insert to authenticated
  with check (private.is_match_recorder(match_id));

create policy "Recorders can update stats in their matches"
  on public.match_slot_stats for update to authenticated
  using (private.is_match_recorder(match_id))
  with check (private.is_match_recorder(match_id));

create policy "Recorders can delete stats in their matches"
  on public.match_slot_stats for delete to authenticated
  using (private.is_match_recorder(match_id));

-- score_entries (append-only: no update or delete)
create policy "Score entries are visible with their match"
  on public.score_entries for select to authenticated
  using (private.can_read_match(match_id));

create policy "The recorder and players can submit scores"
  on public.score_entries for insert to authenticated
  with check (
    submitted_by = (select auth.uid())
    and (private.is_match_recorder(match_id) or private.is_match_player(match_id))
  );

-- ratings (written by the server only)
create policy "Members can see ratings in their groups"
  on public.ratings for select to authenticated
  using (private.is_group_member(group_id));

-- ---------------------------------------------------------------------------
-- Privileges
-- ---------------------------------------------------------------------------

revoke all on
  public.profiles, public.groups, public.group_members, public.sessions,
  public.matches, public.match_slots, public.recorder_slot_labels,
  public.match_slot_stats, public.score_entries, public.ratings, public.slot_claims
from anon, authenticated;

grant select on public.profiles to authenticated;
grant update (display_name) on public.profiles to authenticated;

grant select on public.groups to authenticated;
grant insert (id, name, created_by) on public.groups to authenticated;
grant update (name, deleted_at) on public.groups to authenticated;

grant select, delete on public.group_members to authenticated;
grant update (share_stats) on public.group_members to authenticated;

grant select on public.sessions to authenticated;
grant insert (id, group_id, title, starts_at, duration_minutes, time_zone, recurrence_rule, created_by)
  on public.sessions to authenticated;
grant update (title, starts_at, duration_minutes, time_zone, recurrence_rule, deleted_at)
  on public.sessions to authenticated;

grant select on public.matches to authenticated;
grant insert (id, group_id, session_id, recorded_by, format, played_at) on public.matches to authenticated;
grant update (session_id, played_at, deleted_at) on public.matches to authenticated;

grant select on public.match_slots to authenticated;
grant insert (match_id, slot_number, team) on public.match_slots to authenticated;

grant select, delete on public.recorder_slot_labels to authenticated;
grant insert (match_id, slot_number, recorder_id, label) on public.recorder_slot_labels to authenticated;
grant update (label) on public.recorder_slot_labels to authenticated;

grant select, delete on public.match_slot_stats to authenticated;
grant insert (match_id, slot_number, schema_version, stats) on public.match_slot_stats to authenticated;
grant update (schema_version, stats) on public.match_slot_stats to authenticated;

grant select on public.score_entries to authenticated;
grant insert (id, match_id, submitted_by, team1_games, team2_games) on public.score_entries to authenticated;

grant select on public.ratings to authenticated;

grant all on
  public.profiles, public.groups, public.group_members, public.sessions,
  public.matches, public.match_slots, public.recorder_slot_labels,
  public.match_slot_stats, public.score_entries, public.ratings, public.slot_claims
to service_role;

-- Functions: nothing is callable unless granted here.
revoke all on all functions in schema private from public, anon, authenticated;
grant execute on function
  private.is_group_member(uuid),
  private.is_group_admin(uuid),
  private.is_match_recorder(uuid),
  private.is_match_player(uuid),
  private.can_read_match(uuid),
  private.can_read_slot_stats(uuid, smallint),
  private.can_see_profile(uuid),
  private.session_in_group(uuid, uuid)
to authenticated;
-- Used by a check constraint, so every role that writes scores needs it.
grant execute on function private.score_sets_valid(smallint[], smallint[]) to authenticated, service_role;
grant execute on function private.purge_unclaimed_slot_stats(interval) to service_role;

revoke all on function
  public.create_slot_claim(uuid, smallint),
  public.redeem_slot_claim(text),
  public.leave_match_slot(uuid, smallint)
from public, anon;
grant execute on function
  public.create_slot_claim(uuid, smallint),
  public.redeem_slot_claim(text),
  public.leave_match_slot(uuid, smallint)
to authenticated, service_role;
