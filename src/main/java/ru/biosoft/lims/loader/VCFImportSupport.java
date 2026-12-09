package ru.biosoft.lims.loader;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.logging.Logger;

import com.developmentontheedge.be5.database.DbService;
import ru.biosoft.access.core.DataElementPath;
import ru.biosoft.access.file.GenericFileDataCollection;
import ru.biosoft.lims.SystemSettings;

/**
 * Shared logic for importing a VCF file into a sample's {@code snv_<sample>} /
 * {@code snv_meta_<sample>} tables and, for UCSC-style "chr"-prefixed contigs,
 * recording a chromosome-name mapping so the genome browser can align the track
 * to the reference genome.
 *
 * <p>Used by both the direct VCF import ({@code operations.ImportFilesToProject})
 * and the OpenCRAVAT result import ({@code operations.RunOpenCRAVATOperation}),
 * which previously each carried a copy of this logic.
 */
public final class VCFImportSupport
{
    private static final Logger log = Logger.getLogger(VCFImportSupport.class.getName());

    /**
     * Default hg38 UCSC-to-Ensembl chromosome-name mapping, recorded in the parent
     * collection's {@code .info} when a VCF uses "chr"-prefixed contigs. The
     * genome browser uses it to align the track to an Ensembl-style reference.
     *
     * <p>Can be overridden by the {@code chr_mapping} system setting (section
     * 'lims'); the mapping file itself is distributed with the genome-browser
     * examples (https://github.com/Biosoft-ru/genome-browser-examples, directory
     * ChrMapping) and must be installed on the server before VCF import.
     */
    public static final String CHR_MAPPING = "databases/ChrMapping/ChrMapping/hg38_ucsc_to_ensembl.txt";

    private VCFImportSupport()
    {
    }

    /**
     * Chromosome-name mapping path from the {@code chr_mapping} system setting,
     * falling back to {@link #CHR_MAPPING} when the setting is absent.
     */
    private static String getChrMapping()
    {
        return SystemSettings.getValueWithDefault("lims", "chr_mapping", CHR_MAPPING);
    }

    /**
     * Imports {@code vcfFile} into {@code snv_<sample>} / {@code snv_meta_<sample>}
     * via {@link VCFLoader} (the tables are dropped and recreated), and if the VCF
     * uses UCSC-style "chr"-prefixed contigs, records the chromosome-name mapping
     * in the parent collection's {@code .info} (via {@link DataElementPath}).
     *
     * @param db        the database service
     * @param vcfFile   the VCF file to import (absolute path)
     * @param project   the project name (unused by the loader, kept for symmetry/logging)
     * @param sampleId  the sample whose {@code snv_<id>} tables are (re)created
     * @param dataPath  the DataElementPath of {@code vcfFile} (repo-root-relative), used to
     *                  resolve the parent collection for the chromosome mapping
     * @throws Exception if the import fails
     */
    public static void importVCF(DbService db, File vcfFile, String project, long sampleId, DataElementPath dataPath)
            throws Exception
    {
        VCFLoader loader = new VCFLoader();
        loader.setDb(db);
        loader.load(vcfFile, project, String.valueOf(sampleId));
        log.info("VCF " + vcfFile.getName() + " imported into snv_" + sampleId);

        if (hasChrPrefixedContigs(vcfFile))
        {
            GenericFileDataCollection parent =
                    dataPath.getParentPath().getDataElement(GenericFileDataCollection.class);
            parent.setFileInfo(java.util.Map.of(
                    "name", vcfFile.getName(),
                    "type", "VCF track",
                    "properties", java.util.Map.of("ChrMapping", getChrMapping())));
            log.info("set ChrMapping for " + vcfFile.getName());
        }
    }

    /**
     * Whether the VCF uses UCSC-style "chr"-prefixed contigs (e.g. chr1, chrM).
     * Such files need a chromosome-name mapping for the genome browser to align
     * the track to a reference assembly built from Ensembl-style names.
     *
     * <p>Detects this from the VCF header's {@code ##contig=<ID=chr1,...>} lines
     * and, if there are none, from the CHROM column of the first data row. Only
     * scans the header / first record, so it is cheap even for large VCFs.
     */
    public static boolean hasChrPrefixedContigs(File vcfFile)
    {
        try (BufferedReader br = new BufferedReader(new FileReader(vcfFile)))
        {
            String line;
            while ((line = br.readLine()) != null)
            {
                if (line.startsWith("##contig="))
                {
                    // ##contig=<ID=chr1,length=...,...>  -> the ID is the contig name
                    int idIdx = line.indexOf("ID=");
                    if (idIdx >= 0)
                    {
                        int start = idIdx + 3;
                        int end = line.indexOf(',', start);
                        String contig = (end >= 0 ? line.substring(start, end) : line.substring(start));
                        if (contig.startsWith("chr"))
                            return true;
                    }
                }
                else if (line.startsWith("#"))
                {
                    continue;  // other header line
                }
                else
                {
                    // first data row: CHROM is the first tab-separated field
                    int tab = line.indexOf('\t');
                    String chrom = (tab >= 0 ? line.substring(0, tab) : line);
                    return chrom.startsWith("chr");
                }
            }
        }
        catch (IOException e)
        {
            log.warning("Could not inspect " + vcfFile.getName() + " for chr-prefixed contigs: " + e.getMessage());
        }
        return false;
    }
}
