DELETE FROM systemsettings WHERE section_name = 'lims';

-- Настройки стенда (section 'lims').
-- Значения ниже — типовые для тестового стенда (каталог /opt/lims-test-data).
-- На другом стенде заменить:
--   - data_dir / projects_dir / databases_dir / projects_repo — пути к
--     каталогам с тестовыми данными (репозиторий lims-test-hemotology);
--   - nextflow-trace-api — адрес REST API трассировки Nextflow
--     (http://<host>:<port>/nf, где <host>:<port> — адрес запуска LIMS);
--   - docker_nextflow / stage_input_mode — см. комментарии ниже.
-- Править ДО наполнения БД (скрипт test-stand/systemsettings) или,
-- после наполнения, — через интерфейс «Системные настройки».

<#macro setting key value>
INSERT INTO systemsettings values('lims', ${key?str}, ${value?str});
</#macro>

-- Корневой каталог с данными (репозиторий lims-test-hemotology).
<@setting "data_dir",      "/opt/lims-test-data/lims-test-hemotology/" />
-- Каталог проектов LIMS (внутри data_dir).
<@setting "projects_dir",  "/opt/lims-test-data/lims-test-hemotology/projects/" />
-- Каталог баз данных (референсы и т.п.).
<@setting "databases_dir", "/opt/lims-test-data/lims-test-databases" />
-- Каталог репозитория проектов (git-репозитории проектов).
<@setting "projects_repo", "/opt/lims-test-data/lims-test-hemotology/repo/" />

-- Путь к файлу соответствия имён хромосом UCSC (chr1) -> Ensembl (1).
-- Требуется геномному браузеру: путь записывается в .info при загрузке
-- VCF с chr-контигами, браузер использует его для выравнивания дорожки
-- по референсу Ensembl. Файл hg38_ucsc_to_ensembl.txt скачивается из
-- репозитория https://github.com/Biosoft-ru/genome-browser-examples
-- (каталог ChrMapping) и должен быть установлен на сервере ЗАРАНЕЕ
-- (до загрузки VCF).
<@setting "chr_mapping", "databases/ChrMapping/ChrMapping/hg38_ucsc_to_ensembl.txt" />

-- Каталог с nextflow; используется legacy-кодом NextflowService.
-- Заменить на каталог с исполняемым файлом nextflow, если он нужен.
<@setting "nextflow_dir",       "/opt/nextflow" />
-- Каталог каталогов запусков workflow; используется legacy-кодом.
<@setting "workflow_runs_dir",  "/opt/lims-test-data/lims-test-hemotology/runs/" />

-- REST API трассировки Nextflow (адрес запуска LIMS).
<@setting "nextflow-trace-api", "http://localhost:8200/nf" />

-- Запускать ли Nextflow в docker-контейнерах (true/false).
-- На стенде, где установлены docker и biocontainers-образы, — true.
<@setting "docker_nextflow", "true" />

-- Stage input mode for Nextflow task inputs.
-- 'copy'  -> required on docker-based servers (task containers must receive a
--            real file; a 'symlink' to the data path is not visible inside the
--            task container). Set this to 'copy' on the production/docker server.
-- 'symlink' (or leave the row absent) -> fine for non-docker / local servers.
-- Valid values: symlink, rellink, link, copy.
<@setting "stage_input_mode", "copy" />