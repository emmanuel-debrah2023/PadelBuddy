-- Group invites and naming group members in matches (PAD-12).
--
-- ADR-012 amendment (19 Dec): joining a group means agreeing that its members
-- may name you in that group's matches. The recorder can therefore put a
-- fellow member straight into a slot. Anyone can still remove themselves with
-- leave_match_slot, and stats stay private until that person opts in
-- (group_members.share_stats). People outside the group stay "Player X" until
-- they claim their slot.

-- ---------------------------------------------------------------------------
-- Invite codes
-- ---------------------------------------------------------------------------

create table public.group_invites (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups (id) on delete cascade,
  code_hash text not null
    constraint group_invites_code_hash_key unique,
  created_by uuid references public.profiles (id) on delete set null,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null,
  max_uses integer not null default 20
    constraint group_invites_max_uses_check check (max_uses > 0),
  uses integer not null default 0
    constraint group_invites_uses_check check (uses >= 0)
);
comment on table public.group_invites is
  'Codes to join a group, shareable in a chat. Only a SHA-256 hash is stored. Used through create_group_invite and join_group only.';
create index group_invites_group_id_idx on public.group_invites (group_id);
create index group_invites_created_by_idx on public.group_invites (created_by);

alter table public.group_invites enable row level security;  -- no policies: functions only
revoke all on public.group_invites from anon, authenticated;
grant all on public.group_invites to service_role;

-- Codes are typed by hand, so case, spaces and dashes don't matter.
create function private.normalise_invite_code(p_code text)
returns text
language sql
immutable
set search_path = ''
as $$
  select upper(regexp_replace(coalesce(p_code, ''), '[^A-Za-z0-9]', '', 'g'));
$$;

-- Any member can create a code. It works for 7 days and up to 20 people.
-- Format XXXX-XXXX from 32 characters with no 0/O or 1/I to misread.
create function public.create_group_invite(p_group_id uuid)
returns text
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_alphabet constant text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  v_bytes bytea := extensions.gen_random_bytes(8);
  v_code text;
begin
  if v_uid is null then
    raise exception 'sign in first' using errcode = '42501';
  end if;

  if not exists (
    select 1 from public.group_members gm
    where gm.group_id = p_group_id and gm.user_id = v_uid
  ) then
    raise exception 'only members can invite people to this group' using errcode = '42501';
  end if;

  select string_agg(substr(v_alphabet, (get_byte(v_bytes, g) % 32) + 1, 1), '' order by g)
    into v_code
  from generate_series(0, 7) as g;

  insert into public.group_invites (group_id, code_hash, created_by, expires_at)
  values (
    p_group_id,
    encode(sha256(convert_to(v_code, 'UTF8')), 'hex'),
    v_uid,
    now() + interval '7 days'
  );

  return substr(v_code, 1, 4) || '-' || substr(v_code, 5, 4);
end;
$$;
comment on function public.create_group_invite(uuid) is
  'Members only. Returns a code that lets up to 20 people join the group within 7 days.';

-- Joins the group a code belongs to. Joining a group you are already in is a
-- no-op and does not use up the code.
create function public.join_group(p_code text)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := (select auth.uid());
  v_invite_id uuid;
  v_group_id uuid;
begin
  if v_uid is null then
    raise exception 'sign in first' using errcode = '42501';
  end if;

  select gi.id, gi.group_id
    into v_invite_id, v_group_id
  from public.group_invites gi
  join public.groups g on g.id = gi.group_id
  where gi.code_hash = encode(sha256(convert_to(private.normalise_invite_code(p_code), 'UTF8')), 'hex')
    and gi.expires_at > now()
    and gi.uses < gi.max_uses
    and g.deleted_at is null
  for update of gi;

  if not found then
    raise exception 'this invite code is not valid or has expired' using errcode = 'P0002';
  end if;

  insert into public.group_members (group_id, user_id)
  values (v_group_id, v_uid)
  on conflict (group_id, user_id) do nothing;

  if found then
    update public.group_invites gi
       set uses = gi.uses + 1
     where gi.id = v_invite_id;
  end if;

  return v_group_id;
end;
$$;
comment on function public.join_group(text) is
  'Joins the group an invite code belongs to and returns the group id.';

-- ---------------------------------------------------------------------------
-- Naming players
-- ---------------------------------------------------------------------------

-- True when p_user_id is a member of the group the match belongs to.
create function private.can_name_in_match(p_match_id uuid, p_user_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1
    from public.matches m
    join public.group_members gm on gm.group_id = m.group_id
    where m.id = p_match_id
      and gm.user_id = p_user_id
  );
$$;

drop policy "Recorders can add slots to their matches" on public.match_slots;

create policy "Recorders can add slots and name themselves or group members"
  on public.match_slots for insert to authenticated
  with check (
    private.is_match_recorder(match_id)
    and (
      user_id is null
      or user_id = (select auth.uid())
      or private.can_name_in_match(match_id, user_id)
    )
  );

comment on table public.match_slots is
  'One row per player position. user_id is null for "Player X" (ADR-012). The recorder may name themselves or members of the match''s group; anyone else claims their slot through an invite.';

-- ---------------------------------------------------------------------------
-- Privileges
-- ---------------------------------------------------------------------------

grant insert (user_id) on public.match_slots to authenticated;

revoke all on function private.normalise_invite_code(text) from public, anon, authenticated;
revoke all on function private.can_name_in_match(uuid, uuid) from public, anon;
grant execute on function private.can_name_in_match(uuid, uuid) to authenticated;

revoke all on function
  public.create_group_invite(uuid),
  public.join_group(text)
from public, anon;
grant execute on function
  public.create_group_invite(uuid),
  public.join_group(text)
to authenticated, service_role;
