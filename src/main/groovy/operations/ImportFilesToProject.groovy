package operations

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.logging.Logger

import javax.inject.Inject

import com.developmentontheedge.be5.database.DbService
import com.developmentontheedge.be5.databasemodel.util.DpsUtils
import com.developmentontheedge.be5.operation.OperationResult
import com.developmentontheedge.be5.server.operations.support.GOperationSupport

import com.developmentontheedge.beans.DynamicPropertySet as DPS
import com.developmentontheedge.beans.DynamicPropertySetSupport
import com.developmentontheedge.beans.DynamicProperty
import com.developmentontheedge.beans.BeanInfoConstants

import org.apache.commons.fileupload.FileItem
import org.apache.commons.io.IOUtils
import ru.biosoft.access.core.DataCollection
import ru.biosoft.access.core.DataElementPath
import ru.biosoft.access.file.GenericFileDataCollection
import ru.biosoft.lims.loader.VCFImportSupport
import ru.biosoft.lims.loader.VEPLoader
import ru.biosoft.lims.repository.RepositoryManager
import ru.biosoft.util.TempFiles
import ru.biosoft.util.archive.ArchiveFactory
import ru.biosoft.util.archive.ArchiveEntry
import ru.biosoft.util.ApplicationUtils
import ru.biosoft.lims.util.FileTypeUtils

import ru.biosoft.access.DataCollectionUtils

public class ImportFilesToProject extends GOperationSupport {

    private static final Logger log = Logger.getLogger(ImportFilesToProject.class.getName())

    @Inject
    private RepositoryManager repo

    Map<String, Object> presets

    @Override
    Object getParameters(Map<String, Object> presetValues) throws Exception {
        presets = presetValues

        def prjId = context.getParams().getOrDefault("___prjID", presetValues.get("___prjID"))
        if (prjId != null) {
            prjId = Long.valueOf(prjId.toString())
        }

        params.projectId = [value: prjId,
            DISPLAY_NAME: "Project", TYPE: Long,
            HIDDEN: true, CAN_BE_NULL: false]

        // Display the project name as a read-only label
        def projectName = prjId ? db.oneString("SELECT name FROM projects WHERE ID = ?", prjId) : ""
        params.projectName = [value: projectName,
            DISPLAY_NAME: "Importing to project",
            TYPE: String,
            HIDDEN: false,
            READ_ONLY: true,
            CAN_BE_NULL: true]

        params.files = [TYPE: java.io.File,
            DISPLAY_NAME: "Files to import",
            CAN_BE_NULL: false]
        params.files.setAttribute(BeanInfoConstants.MULTIPLE_SELECTION_LIST, true)

        // Sample selector: a project's samples plus a "no sample" option.
        // The chosen sample is stored in file_info.entity='samples'/entityID;
        // VCF/VEP files need this to be importable (snv_ tables are named by sample).
        List<String[]> sampleTagList = [
            [
                "",
                localize("{{{NoSample}}}")
            ] as String[]
        ]
        if (prjId != null) {
            def sampleRows = db.listWithParams("SELECT ID, title FROM samples WHERE project = ? ORDER BY title", prjId)
            for (def s : sampleRows) {
                sampleTagList << [
                    s.$ID.toString(),
                    s.$title?.toString()
                ] as String[]
            }
        }
        String[][] sampleTags = new String[sampleTagList.size()][2]
        for (int i = 0; i < sampleTagList.size(); i++) {
            sampleTags[i] = sampleTagList.get(i)
        }
        DynamicProperty sampleProp = new DynamicProperty("sampleId", "Sample", String.class)
        sampleProp.setAttribute(BeanInfoConstants.TAG_LIST_ATTR, sampleTags)
        sampleProp.setAttribute(BeanInfoConstants.CAN_BE_NULL, true)
        params.add(sampleProp)
        // Small-letters hint (like LoadProject's sequencesFile label).
        dpsHelper.addLabelRaw(params, localize("{{{NoSampleHint}}}"))

        // For projects with no samples yet, offer to create one automatically.
        boolean noSamples = sampleTags.length == 1 // only the "no sample" option
        if (noSamples) {
            params.createSample = [value: true,
                DISPLAY_NAME: "Create sample automatically", TYPE: Boolean,
                CAN_BE_NULL: true]
        }

        // "Import into the database" flag. Always present: it is a no-op unless a
        // sample is selected AND the upload contains a VCF/VEP (invoke only loads
        // VCFs/VEP files into snv_<sample> tables in that case). It is deliberately NOT made
        // conditional on the sample via RELOAD_ON_CHANGE — a RELOAD_ON_CHANGE
        // reload re-renders the form and detaches the file-upload control's
        // selected File objects, so the files would silently go missing.
        params.importToSql = [value: true,
            DISPLAY_NAME: "Import into the database", TYPE: Boolean,
            CAN_BE_NULL: true]
        dpsHelper.addLabelRaw(params, localize("{{{VcfImportHint}}}") )

        params.comment = [value: "", TYPE: String,
            DISPLAY_NAME: "Comment",
            CAN_BE_NULL: true]

        params = DpsUtils.setValues(params, presetValues)

        return params
    }

    @Override
    public void invoke(Object parameters) throws Exception {
        DPS params = parameters as DPS ?: new DynamicPropertySetSupport()
        Long projectId = params.$projectId
        if (projectId != null) {
            projectId = Long.valueOf(projectId.toString())
        }
        String comment = params.$comment?.toString() ?: ""
        // Selected sample ("" or null = no sample). Stored in file_info.entityID.
        def sampleIdVal = params.getValue("sampleId")?.toString()
        Long sampleId = (sampleIdVal != null && !sampleIdVal.isBlank()) ? Long.valueOf(sampleIdVal) : null
        // "Create sample automatically" — only shown for projects with no samples.
        def createSampleVal = params.getValue("createSample")
        boolean createSample = createSampleVal == Boolean.TRUE || "true".equalsIgnoreCase(createSampleVal?.toString())
        // "Import into the database": when on, any VCF among the uploaded files
        // is loaded into the snv_<sample> tables via VCFLoader (like the result
        // of an OpenCRAVAT run). The checkbox is always present; it is a no-op
        // unless a sample is selected (the import below is guarded on sampleId).
        // Treat an absent value as "import" so the behavior doesn't depend on
        // the preset round-trip of the flag.
        def importToSqlVal = params.getValue("importToSql")
        boolean importToSql = importToSqlVal == null || importToSqlVal == Boolean.TRUE || "true".equalsIgnoreCase(importToSqlVal?.toString())

        if (projectId == null) {
            setResult(OperationResult.error("Project is not specified"))
            return
        }

        String repoPath = repo.getRepositoryPath()
        if (repoPath == null) {
            setResult(OperationResult.error("Repository is not available"))
            return
        }

        DataElementPath parentPath = DataElementPath.create(repoPath)

        // Find the project's DataCollection by name
        def projectName = db.oneString("SELECT name FROM projects WHERE ID = ?", projectId)
        if (projectName == null) {
            setResult(OperationResult.error("Project not found"))
            return
        }

        DataElementPath projectPath = parentPath.getChildPath(projectName)
        if (!DataElementPath.create(projectPath.toString()).exists()) {
            setResult(OperationResult.error("Project directory does not exist. Create the project via LoadProject first, or create the directory manually."))
            return
        }

        // "Create sample automatically": for a project with no samples, create
        // sample1/sample2/... and assign it to the imported files.
        if (createSample && sampleId == null) {
            try {
                sampleId = nextAutoSampleId(projectId)
            } catch (Exception e) {
                setResult(OperationResult.error("Failed to create a sample: " + e.message))
                return
            }
        }

        DataCollection samples = DataCollectionUtils.createSubCollection(projectPath.getChildPath("samples"), true)

        // The 'files' value is a String[] of uploaded file names (one per file,
        // in order) — the servlet container stages each file and it is retrieved
        // by name via getFileItem(). A single-file upload is a length-1 array.
        Object[] files = params.$files
        String[] fileNames = params.$files as String[]
        List<String> errors = []
        int imported = 0
        // Collect paths of files actually imported (newly created on disk)
        List<String> importedPaths = []
        // Collect paths of directories created by archive unpacking, registered
        // in file_info with a 'folder' type
        List<String> importedFolders = []
        FileItem fileItem = null;
        for(int i = 0; i < files.length; i++) {
            fileItem = getFileItem( files[i] )
            String fileName = files[i];
            if (fileItem == null || fileItem.isFormField()) {
                errors.add("Invalid file upload: ${fileName}")
                continue
            }

            File tempFile = new File(TempFiles.getTempDirectory(), fileName)
            try {
                fileItem.inputStream.withCloseable { ins ->
                    tempFile.withOutputStream { outs ->
                        IOUtils.copy(ins, outs)
                    }
                }

                // Handle archives: use RepositoryManager's built-in unpacker
                def archiveFile = ArchiveFactory.getArchiveFile(tempFile)
                if (archiveFile != null) {
                    RepositoryManager.importArchiveFile(tempFile, samples, importedPaths, importedFolders)
                    imported++
                } else {
                    // Single file: copy to samples directory
                    File destFile = RepositoryManager.getChildFile(samples, fileName)
                    ApplicationUtils.copyFile(destFile, tempFile, null)
                    importedPaths.add(samples.getCompletePath().getChildPath(fileName).toString())
                    imported++
                }
            } catch (Exception e) {
                errors.add("Error importing ${fileName}: ${e.message}")
            } finally {
                tempFile.delete()
            }
        }

        // Create file_info records only for files that were just imported.
        // importedPaths are DataElementPath strings (repo-root-relative); the
        // absolute file is resolved via the parent DataCollection (repoPath is a
        // repo-internal path, not a disk path, so it cannot be used with new File).
        for (String pathStr in importedPaths) {
            def existing = db.oneLong(
                    "SELECT ID FROM file_info WHERE path = ? AND project = ?",
                    pathStr, projectId)
            if (existing != null) continue

            File absFile = resolveRepositoryFile(pathStr)
            if (absFile == null) continue
            def typeID = FileTypeUtils.getOrCreateTypeId(db, absFile)
            database.file_info << [
                fileName: new File(pathStr).getName(),
                fileType: typeID,
                path: pathStr,
                size: absFile.length(),
                project: projectId,
                entity: "samples",
                entityID: sampleId,
                comment: comment
            ]
        }

        // Register directories created by archive unpacking with a 'folder' file type
        if (!importedFolders.isEmpty()) {
            def folderTypeId = FileTypeUtils.getOrCreateFolderTypeId(db)
            for (String folderPath in importedFolders) {
                def existing = db.oneLong(
                        "SELECT ID FROM file_info WHERE path = ? AND project = ?",
                        folderPath, projectId)
                if (existing != null) continue

                    database.file_info << [
                        fileName: new File(folderPath).getName(),
                        fileType: folderTypeId,
                        path: folderPath,
                        size: 0,
                        project: projectId,
                        entity: "samples",
                        entityID: sampleId,
                        comment: comment
                    ]
            }
        }

        // Import VCFs and VEP files into the snv_<sample> tables (when the
        // user opted in and a sample is set), BEFORE the success/failure
        // message, so failures show up in it. VCFs are imported first: VEP
        // annotations are linked to variants already present in snv_<sample>.
        int sqlImported = 0
        int vepImported = 0
        if (importToSql && sampleId != null) {
            sqlImported = importVCFsToSql(projectId, sampleId, importedPaths, errors)
            vepImported = importVEPsToSql(projectId, sampleId, importedPaths, errors)
        }

        if (errors.isEmpty()) {
            def sqlParts = []
            if (sqlImported > 0) sqlParts << "${sqlImported} VCF(s)"
            if (vepImported > 0) sqlParts << "${vepImported} VEP file(s)"
            String sqlPart = sqlParts ? ", " + sqlParts.join(" and ") + " imported into the database" : ""
            setResult(OperationResult.finished("Imported ${imported} file(s)${sqlPart}"))
        } else {
            setResult(OperationResult.finished("Some files failed: " + String.join("\n", errors)))
        }
    }

    /**
     * Resolves a DataElementPath string (repo-root-relative) to an absolute
     * file on disk via the parent collection's root folder.
     *
     * <p>{@link #repo getRepositoryPath()} returns a repo-internal path, not a
     * disk path, so it cannot be used with {@code new File}. The correct way is
     * to walk the path's parent DataCollection and ask it for the child file.
     * Returns {@code null} if the path is empty or its parent collection is not
     * a file-based collection.</p>
     */
    private File resolveRepositoryFile(String pathStr) {
        if (pathStr == null || pathStr.trim().isEmpty()) return null
        try {
            DataElementPath dep = DataElementPath.create(pathStr)
            GenericFileDataCollection parent = dep.getParentPath().getDataElement(GenericFileDataCollection.class)
            return parent?.getFile(dep.getName())
        } catch (Exception e) {
            log.severe("Could not resolve repository path " + pathStr + ": " + e.getMessage())
            return null
        }
    }

    /**
     * Imports the sample-assigned VCF files that were just imported into the
     * snv_&lt;sample&gt; tables via VCFLoader (the same way the result of an
     * OpenCRAVAT run is imported). Returns the number of files imported.
     */
    private int importVCFsToSql(Long projectId, Long sampleId, List<String> importedPaths, List<String> errors) {
        def prjRow = db.recordWithParams("SELECT name FROM projects WHERE id = ?", projectId)
        String prjName = prjRow?.getString("name")
        int count = 0
        for (String pathStr in importedPaths) {
            String fileName = new File(pathStr).getName()
            if (!FileTypeUtils.isVCFFile(fileName)) continue

            File absFile = resolveRepositoryFile(pathStr)
            if (absFile == null || !absFile.exists()) {
                errors.add("VCF import: file not found: ${fileName}")
                continue
            }
            try {
                // Loads the VCF into snv_<sample> / snv_meta_<sample> and, for
                // chr-prefixed contigs, records the genome-browser chromosome
                // mapping (shared with RunOpenCRAVATOperation).
                VCFImportSupport.importVCF(db, absFile, prjName, sampleId, DataElementPath.create(pathStr))
                count++
            } catch (Exception e) {
                log.severe("VCF import failed for ${fileName}: ${e.message}")
                errors.add("Failed to import ${fileName} into the database: ${e.message}")
            }
        }
        return count
    }

    /**
     * Imports the sample-assigned VEP annotation files into the snv_ /
     * snv_features_ tables of the sample via VEPLoader. VEP rows are linked
     * to variants already present in snv_<sample> (SNV-level fields are
     * merged into the row's attributes JSON, per-transcript data goes to
     * snv_features_<sample>), so the VCFs must be imported first — this
     * method runs after the VCF pass.
     */
    private int importVEPsToSql(Long projectId, Long sampleId, List<String> importedPaths, List<String> errors) {
        def prjRow = db.recordWithParams("SELECT name FROM projects WHERE id = ?", projectId)
        String prjName = prjRow?.getString("name")
        int count = 0
        for (String pathStr in importedPaths) {
            String fileName = new File(pathStr).getName()
            if (!FileTypeUtils.isVEPFile(fileName)) continue

            File absFile = resolveRepositoryFile(pathStr)
            if (absFile == null || !absFile.exists()) {
                errors.add("VEP import: file not found: ${fileName}")
                continue
            }
            try {
                VEPLoader loader = new VEPLoader()
                loader.setDb(db)
                loader.load(absFile, prjName, String.valueOf(sampleId))
                count++
            } catch (NullPointerException e) {
                // VEPLoader.preload throws NPE when snv_<sample> does not
                // exist yet: VEP annotations can only be linked to variants
                // loaded from the sample's VCF file.
                log.severe("VEP import failed for ${fileName}: ${e.message}")
                errors.add("VEP import ${fileName}: SNV table for the sample is missing — import the sample's VCF file first")
            } catch (Exception e) {
                log.severe("VEP import failed for ${fileName}: ${e.message}")
                errors.add("Failed to import ${fileName} into the database: ${e.message}")
            }
        }
        return count
    }

    /**
     * Creates a new sample titled sample1, sample2, ... (the next free
     * sequential number for the project) and returns its ID.
     */
    private Long nextAutoSampleId(long projectId) {
        int next = 1
        def rows = db.listWithParams("SELECT title FROM samples WHERE project = ?", projectId)
        for (def r : rows) {
            def t = r.$title?.toString()
            if (t == null) continue
                def m = (t =~ /sample(\d+)$/)
            if (m.find()) {
                int n = m.group(1).toInteger()
                if (n >= next) next = n + 1
            }
        }
        String title = "sample" + next
        // database.<entity> << [...] returns the generated autoincrement ID.
        return (Long) (database.samples << [project: projectId, title: title])
    }
}
