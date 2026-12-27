-- Класс сбоя запуска рядом с текстом ошибки. null — запуск удачный или сделан до этой миграции.
alter table run add column error_code text;
-- Повторная доставка уже закрытой группы: ищем её последний инцидент.
create index incident_group on incident (group_key, t_run desc) where group_key is not null;
