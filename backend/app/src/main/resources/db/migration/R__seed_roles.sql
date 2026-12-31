-- The system roles and their authorities (docs/spring-platform-adoption.md §4.2, D2). Repeatable: an
-- edit runs again on the next migrate. The authorities are the modules' `*Permission` catalogues;
-- platform-security's PermissionRegistry refuses to start on one no catalogue declares, and
-- RoleSeedTest checks the owner holds every one except the e-mail Worker's.
insert into roles (name, description, system) values
    ('owner', 'The sole trader: every endpoint except e-mail intake', true),
    ('intake-edge', 'The e-mail Worker: delivers received e-mails only', true)
on conflict (name) do update set description = excluded.description, system = excluded.system;

delete from role_permissions where role_name in ('owner', 'intake-edge');
insert into role_permissions (role_name, authority) values
    ('owner', 'accounting:invoice:read'),
    ('owner', 'accounting:invoice:write'),
    ('owner', 'accounting:extraction:run'),
    ('owner', 'accounting:document:read'),
    ('owner', 'accounting:document:upload'),
    ('owner', 'accounting:bank:read'),
    ('owner', 'accounting:bank:import'),
    ('owner', 'accounting:bank:write'),
    ('owner', 'accounting:filing:read'),
    ('owner', 'accounting:filing:write'),
    ('owner', 'accounting:filing:approve'),
    ('owner', 'accounting:filing:submit'),
    ('owner', 'accounting:filing:nav-submit'),
    ('owner', 'accounting:profile:read'),
    ('owner', 'accounting:profile:write'),
    ('owner', 'accounting:settings:read'),
    ('owner', 'accounting:settings:write'),
    ('owner', 'accounting:inbox:read'),
    ('owner', 'accounting:inbox:write'),
    ('owner', 'accounting:dashboard:read'),
    ('owner', 'accounting:obligation:write'),
    ('owner', 'accounting:audit:read'),
    ('owner', 'accounting:fx:read'),
    ('owner', 'accounting:fx:write'),
    ('owner', 'accounting:nav:sync'),
    ('owner', 'accounting:operations:read'),
    ('owner', 'accounting:operations:run'),
    ('owner', 'accounting:operations:report-csp'),
    ('owner', 'accounting:reference:read'),
    ('owner', 'accounting:partner:read'),
    ('owner', 'accounting:partner:write'),
    ('owner', 'accounting:asset:read'),
    ('owner', 'accounting:asset:write'),
    ('intake-edge', 'accounting:intake:submit');
