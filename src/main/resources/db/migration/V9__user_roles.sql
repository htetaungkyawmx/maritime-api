-- Admins add and remove users; operators use the dashboard. Every user so far could do everything, so stays an admin.
alter table app_user add column role text not null default 'ADMIN' check (role in ('ADMIN', 'OPERATOR'));
alter table app_user alter column role set default 'OPERATOR';
