DELETE FROM systemsettings WHERE section_name = 'lims';

<#macro setting key value>
INSERT INTO systemsettings values('lims', ${key?str}, ${value?str});
</#macro>

<@setting "projects_dir",       "C:/projects/genespace/lims-test-hemotology/projects/" />

<@setting "nextflow_dir",       "C:/projects/genespace/nextflow/" />
<@setting "workflow_runs_dir",  "C:/projects/genespace/nextflow/runs/" />

<@setting "nextflow-trace-api", "http://172.30.128.1:8200/nf" />

-- Stage input mode for Nextflow task inputs.
-- 'copy'  -> required on docker-based servers (task containers must receive a
--            real file; a 'symlink' to the data path is not visible inside the
--            task container). Set this to 'copy' on the production/docker server.
-- 'symlink' (or leave the row absent) -> fine for non-docker / local servers.
-- Valid values: symlink, rellink, link, copy.
<@setting "stage_input_mode", "symlink" />

-- Base URL of the genome browser for "Open in GB" links in SNV tables
-- (SnvTableQueryExecutor). Keep the LIMS-embedded client page below to
-- preserve current behavior, or point it to a standalone genome-browser
-- app on the same server (e.g. http://localhost:9997/ — note BioUML
-- typically occupies 8000) — its web client parses the same
-- #de/&track/&pos hash parameters.
<@setting "genomebrowser_url", "/static-extra/genomebrowser2.html" />
