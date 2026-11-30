package operations

import com.developmentontheedge.beans.DynamicPropertySet
import com.developmentontheedge.beans.DynamicPropertySetSupport
import com.developmentontheedge.be5.databasemodel.util.DpsUtils
import com.developmentontheedge.be5.operation.OperationResult
import com.developmentontheedge.be5.server.operations.support.GOperationSupport

/**
 * Custom Edit operation for workflow_info.
 *
 * The standard SilentEditOperation issues a full-row UPDATE through the be5
 * data-collection layer, which binds the JSON-typed `params` column as a plain
 * string (character varying). Postgres rejects the implicit varchar -> json
 * cast (SQLState 42804). This operation performs the same update as raw SQL
 * with an explicit `params = ?::json` cast, then closes the modal form exactly
 * like SilentEditOperation does.
 */
public class EditWorkflowOperation extends GOperationSupport
{
    @Override
    Object getParameters(Map<String, Object> presetValues) throws Exception
    {
        // Build the same form the standard EditOperation would: one editable
        // field per non-autoincrement entity column, pre-filled from the record.
        def record = database.workflow_info.get(context.records[0])
        def dps = new DynamicPropertySetSupport()
        dpsHelper.addDpExcludeAutoIncrement(dps, getInfo().getModel(), context.getParams())
        DpsUtils.setValues(dps, record)
        DpsUtils.setValues(dps, presetValues)
        return dpsHelper.setOperationParams(dps, context.getParams())
    }

    @Override
    public void invoke(Object parameters) throws Exception
    {
        def p = dpsHelper.filterEntityParams(getInfo().getEntity(), (DynamicPropertySet) parameters)
        Long id = context.records[0]

        def fileInfo   = p.getValue("file_info")
        def title      = p.getValue("title")
        def description = p.getValue("description")
        def comment    = p.getValue("comment")
        def paramsJson = p.getValue("params")

        // `params` is a JSON column: bind it explicitly cast to json so Postgres
        // accepts it (the data-collection layer would send it as varchar).
        db.updateRaw(
            "UPDATE workflow_info SET file_info=?, title=?, description=?, comment=?, " +
            "params=?::json, whoModified___=?, modificationDate___=CURRENT_TIMESTAMP WHERE ID=?",
            fileInfo, title, description, comment, paramsJson,
            userInfo.getUserName(), id)

        setResult(OperationResult.finished(null, null, 0))
    }
}
