package ru.biosoft.nextflow;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.json.JsonArray;
import javax.json.JsonNumber;
import javax.json.JsonObject;
import javax.json.JsonString;
import javax.json.JsonValue;
import javax.servlet.RequestDispatcher;

import com.developmentontheedge.be5.database.DbService;
import com.developmentontheedge.be5.database.QRec;
import com.developmentontheedge.be5.web.Request;
import com.developmentontheedge.be5.web.Response;

import ru.biosoft.lims.SystemSettings;

@Singleton
public class TraceController extends NextflowController
{
	@Inject 
	protected DbService db;

    @Inject 
    protected NextflowService nf;

    private static final Logger log = Logger.getLogger( TraceController.class.getName() );

    // Cap for a single task log copied into task_runs.log — guards against huge
    // .command.log files bloating the database and the log popup.
    private static final int MAX_TASK_LOG_BYTES = 2 * 1024 * 1024;

    // Create a thread pool for background tasks
    private final ExecutorService executor = Executors.newFixedThreadPool( 10 );
    private final HttpClient httpClient = HttpClient.newBuilder().executor( executor ).build();
	
    @Override
    protected String process(Request req, Response res, JsonObject body) throws Exception
    {
    	String uri = req.getRequestUri();
    	String[] tokens = uri.split("/"); 

    	String method = req.getRawRequest().getMethod();
    	
        if( "POST".equals( method ) && "create".equals( tokens[3] ) )
   			return create(req, body);

    	// request: /nf/trace/workflowId/[begin/complete/heartbeat/progress]
    	if( "PUT".equals(method) && tokens[3] != null && tokens[4] != null )
    	{
    		int workflowId = Integer.parseInt(tokens[3]);
    		
    		switch(tokens[4])
    		{
    			case "begin": 	  return begin    (req, body, workflowId ); 
    			case "progress":  return progress (req, body, workflowId ); 
    			case "complete":  return complete (req, body, workflowId );
    			case "heartbeat": return heartbeat(req, body, workflowId );
    		}
    	}
    			
    	throw unknownRequest(req);
    }

    protected String create(Request req, JsonObject body) throws Exception
    {
        String workflowId = null;
        if( JsonObject.EMPTY_JSON_OBJECT.equals( body ) )
        {
            Map<String, String[]> params = req.getParameters();
            if( params.containsKey( "workflowId" ) && params.get( "workflowId" ) != null )
                workflowId = params.get( "workflowId" )[0];
            else if( params.containsKey( "workspaceId" ) && params.get( "workspaceId" ) != null )
                workflowId = params.get( "workspaceId" )[0];

        }
        else
            workflowId = body.getString( "workflowId" );
        db.updateRaw("UPDATE workflow_runs SET status='created', create_request=?::jsonb WHERE id=?",
        		body.toString(), Integer.parseInt(workflowId));

    	return "{ \"workflowId\":\"" + workflowId + "\"}";
    }

    protected String begin(Request req, JsonObject body, int workflowId) throws Exception
    {
        db.updateRaw("UPDATE workflow_runs SET status='in progress', begin_request=?::jsonb WHERE id=?",
        		body.toString(), workflowId);

    	// pending:
    	// watchUrl: "${serverUrl}/watch/${workflow.id}"
    	return "{ \"workflowId\":\"" + workflowId + "\"}";
    }

    protected String progress(Request req, JsonObject body, int workflowId) throws Exception
    {
        db.updateRaw("UPDATE workflow_runs SET status='in progress', progress_request=?::jsonb WHERE id=?",
        		body.toString(), workflowId);
        Long projectId = db.oneLong( "SELECT project FROM workflow_runs WHERE id=?", workflowId );
        JsonArray tasks = body.getJsonArray( "tasks" );
        processTasks( tasks, workflowId, projectId );
        syncTaskLogs( workflowId );
    	
    	return "{ \"workflowId\":\"" + workflowId + "\", \"status\":\"OK\"}";
    }

    private void processTasks(JsonArray tasks, int workflowId, Long projectId)
    {
        for ( int i = 0; i < tasks.size(); i++ )
        {
            JsonObject task = tasks.getJsonObject( i );
            int taskRunId = task.getInt( "taskId" );
            String status = task.getString( "status" );
            Timestamp start = getDateTime( task.get( "start" ) );
            Timestamp end = getDateTime( task.get( "complete" ) );

            /*
             * {"taskId":5,
             * "status":"NEW","hash":"b7/a07f7a","name":"multiQC","exit":2147483647,
             * "submit":null,"start":null,"process":"multiQC","tag":null,"module":[],
             * "container":"quay.io/biocontainers/multiqc:1.21--pyhdfd78af_0","attempt":1,
             * "script":"\n    multiqc .\n    ","scratch":null,
             * "workdir":"/tmp/lims_20260115092847926.tmp/3875705983264562470/work/b7/a07f7a59320ddd136e793849f7ea75",
             * "queue":null,"cpus":1,"memory":null,"disk":null,"time":null,"env":null,
             * "executor":"local","cloudZone":null,"machineType":null,"priceModel":null}
             */

            //TODO: sample - parse from parameters?

            String sql = "SELECT id FROM task_runs WHERE workflow=? AND task_run_id=?";
            Long taskId = db.oneLong( sql, workflowId, taskRunId );

            if( taskId == null )
            {
                String sqlInsert = "INSERT INTO task_runs(project, workflow, task_run_id, status) VALUES(?, ?, ?, ?)";
                taskId = (Long) db.insert( sqlInsert, projectId, workflowId, taskRunId, "scheduled" );
            }
            if( start != null )
                db.updateRaw( "UPDATE task_runs SET status=?, run_info=?::jsonb, start=?, \"end\"=? WHERE id=?", status, task.toString(), start, end, taskId );
            else
                db.updateRaw( "UPDATE task_runs SET status=?, run_info=?::jsonb, \"end\"=? WHERE id=?", status, task.toString(), end, taskId );

        }
    }

    private Timestamp getDateTime(Object dateObj)
    {
        if( dateObj == null || JsonObject.NULL.equals( dateObj ) )
            return null;
        String dateStr = null;
        if( dateObj instanceof String )
            dateStr = (String) dateObj;
        else if( dateObj instanceof JsonString )
            dateStr = ((JsonString) dateObj).getString();
        if( dateStr == null )
            return null;
        OffsetDateTime odt = OffsetDateTime.parse( dateStr );
        Instant instant = odt.toInstant();
        return Timestamp.from( instant );
    }

    protected String complete(Request req, JsonObject body, int workflowId) throws Exception
    {
        // Final log sync: work directories of failed tasks still exist at this
        // point. For succeeded tasks nextflow's cleanup has already removed the
        // .command.* files, so their logs stay as synced during the run.
        syncTaskLogs( workflowId );

        JsonObject wf = body.getJsonObject( "workflow" );

        boolean success = wf.getBoolean( "success", false );
        JsonValue exitStatus = wf.get( "exitStatus" );
        String status = success ? "succeeded"
                : (exitStatus != null && !exitStatus.equals( JsonValue.NULL ) 
                && (exitStatus instanceof JsonNumber && ((JsonNumber) exitStatus).intValue() == 0)) ? "succeeded"
                        : "failed";

        db.updateRaw( "UPDATE workflow_runs SET status=?, completion_time=CURRENT_TIMESTAMP, complete_request=?::jsonb WHERE id=?", status, body.toString(), workflowId );
        if( status == "failed" )
        {
            String msg = wf.getString( "errorMessage", "" );
            db.updateRaw( "UPDATE workflow_runs SET log=? WHERE id=?", msg, workflowId );
        }

        String traceApiUrl = null;
        try {
            traceApiUrl = SystemSettings.getNextflowTraceAPI();
        } catch (NullPointerException e) {
            log.warning( "nextflow-trace-api setting not found, falling back to server URL" );
        }
        String base = (traceApiUrl != null) ? traceApiUrl : req.getServerUrl() + "/nf";
        String targetUrl = base + "/parse/results?workflowId=" + workflowId;
        log.log( Level.INFO, "Parse results request: " + targetUrl );
        String jsonParams = "{\"workflowId\": " + workflowId + "}";
        HttpRequest asyncRequest = HttpRequest.newBuilder().uri( URI.create( targetUrl ) ).POST( HttpRequest.BodyPublishers.ofString( jsonParams ) ).build();

        httpClient.sendAsync( asyncRequest, HttpResponse.BodyHandlers.discarding() );

        return "{ \"workflowId\":\"" + workflowId + "\", \"status\":\"OK\"}";
    }

    protected String heartbeat(Request req, JsonObject body, int workflowId) throws Exception
    {
        db.updateRaw( "INSERT INTO nf_heartbeat(workflow_id, heartbeat_request) VALUES (?, ?::jsonb)",
        		workflowId, body.toString());

        // Near-live log update: a long-running task keeps appending to its
        // .command.log while the workflow is in progress.
        syncTaskLogs( workflowId );

        return "{ \"workflowId\":\"" + workflowId + "\", \"status\":\"OK\"}";
    }

    /**
     * Copies nextflow task logs from the tasks' work directories into task_runs.log.
     * <p>
     * The tower progress payload carries no log content — only the task work
     * directory (stored in task_runs.run_info by {@link #processTasks}). Nextflow
     * writes task stdout/stderr to .command.log (combined), .command.out and
     * .command.err inside that directory. Nextflow's cleanup deletes these files
     * when a task succeeds, so this sync runs on every progress/heartbeat callback
     * and captures logs while tasks run; after completion the last synced content
     * remains in task_runs.log.
     */
    private void syncTaskLogs( int workflowId )
    {
        try
        {
            List<QRec> tasks = db.listWithParams(
                    "SELECT id, run_info->>'workdir' AS workdir FROM task_runs WHERE workflow=?", workflowId );
            for( QRec task : tasks )
            {
                String logText = readTaskLog( task.getString( "workdir" ) );
                if( logText != null && !logText.isBlank() )
                    db.updateRaw( "UPDATE task_runs SET log=? WHERE id=?", logText, task.getLong( "id" ) );
            }
        }
        catch( Exception e )
        {
            log.warning( "Failed to sync task logs for workflow " + workflowId + ": " + e.getMessage() );
        }
    }

    private String readTaskLog( String workdir )
    {
        if( workdir == null || workdir.isBlank() )
            return null;
        Path dir = Paths.get( workdir );
        // .command.log is the combined stdout+stderr file written by the task wrapper
        String combined = readBounded( dir.resolve( ".command.log" ) );
        if( combined != null && !combined.isBlank() )
            return combined;
        String out = readBounded( dir.resolve( ".command.out" ) );
        String err = readBounded( dir.resolve( ".command.err" ) );
        if( out == null && err == null )
            return null;
        StringBuilder sb = new StringBuilder();
        if( out != null && !out.isBlank() )
            sb.append( out );
        if( err != null && !err.isBlank() )
        {
            if( sb.length() > 0 )
                sb.append( "\n" );
            sb.append( err );
        }
        return sb.toString();
    }

    private String readBounded( Path file )
    {
        try
        {
            if( !Files.isRegularFile( file ) )
                return null;
            try( InputStream in = Files.newInputStream( file ) )
            {
                byte[] buf = in.readNBytes( MAX_TASK_LOG_BYTES + 1 );
                String text = new String( buf, StandardCharsets.UTF_8 );
                if( buf.length > MAX_TASK_LOG_BYTES )
                    text = text.substring( 0, MAX_TASK_LOG_BYTES ) + "\n... [log truncated] ...\n";
                return text;
            }
        }
        catch( Exception e )
        {
            log.warning( "Failed to read task log " + file + ": " + e.getMessage() );
            return null;
        }
    }

}
