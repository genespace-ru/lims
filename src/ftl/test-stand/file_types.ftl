DELETE FROM file_types;

<#macro TYPE id, suffix, description, comment="null">
INSERT INTO file_types(id, suffix, description, comment)
            values(${id}, ${suffix?str}, ${description?str}, ${comment});
</#macro>

<@TYPE 1, ".fastq", "Данные секвенирования в формате fastq." />
<@TYPE 2, ".fastq.gz", "Данные секвенирования в формате fastq, архивированные." />
<@TYPE 3, "_r1.fastq.gz", "Данные секвенирования в формате fastq, архивированные, прямые прочтения." />
<@TYPE 4, "_r2.fastq.gz", "Данные секвенирования в формате fastq, архивированные, обратные прочтения." />

<@TYPE 5, "_fastqc.html", "Отчет по контролю качества, главный html файл." />
<@TYPE 6, "_fastqc.zip", "Отчет по контролю качества, архив html файлов." />
<@TYPE 7, "_r1_fastqc.html", "Отчет по контролю качества, главный html файл, прямые прочтения." />
<@TYPE 8, "_r2_fastqc.html", "Отчет по контролю качества, главный html файл, обратные прочтения." />
<@TYPE 9, "_r1_fastqc.zip", "Отчет по контролю качества, архив html файлов, прямые прочтения." />
<@TYPE 10, "_r2_fastqc.zip", "Отчет по контролю качества, архив html файлов, обратные прочтения." />

<@TYPE 11, ".text", "Generic text file" />
<@TYPE 12, ".binary", "Generic binary file" />
<@TYPE 13, ".wdl", "Скрипт Workflow Description Language." />
<@TYPE 14, "folder", "Папка с данными" />
<@TYPE 15, ".fq.gz", "Данные секвенирования в формате fastq, архивированные." />
<@TYPE 16, ".fq", "FASTQ file" />

<@TYPE 17, "multiqc_report.html", "Отчет по контролю качества для проекта целиком." />
<@TYPE 18, "multiqc_fastqc.txt", "Отчет по контролю качества для проекта целиком, в csv формате, для импорта." />

<@TYPE 19, ".vcf", "Данные генотипирования." />
<@TYPE 20, ".vep", "Данные аннотирования SNV программой VEP." />
<@TYPE 21, ".nf", "Сценарий Nextflow." />

<@TYPE 22, ".fasta", "Последовательности в формате FASTA." />
<@TYPE 23, ".fa", "Последовательности в формате FASTA (короткий суффикс)." />
<@TYPE 24, ".sam", "Сопоставленные прочтения в формате SAM." />
<@TYPE 25, ".bam", "Сопоставленные прочтения в формате BAM (бинарный SAM)." />
<@TYPE 26, ".cram", "Сопоставленные прочтения в формате CRAM (сжатый, требует референс)." />
<@TYPE 27, ".bed", "BED-файл (координаты/треки)." />
<@TYPE 28, ".bedGraph", "Треки покрытия/сигнала в формате bedGraph." />
<@TYPE 29, ".wig", "Треки покрытия/сигнала в формате WIG." />
<@TYPE 30, ".bigBed", "Треки/покрытие в формате bigBed (бинарный BED)." />

-- Синхронизация autoincrement-sequence с явными ID выше:
-- без этого первый же insert приложения (например, создание
-- generic-типа .text/.binary или нового типа через UI) упадёт
-- с duplicate key, т.к. sequence останется на 1.
-- Число 31 = максимальный ID выше (30) + 1; при добавлении типов
-- увеличить оба значения. ALTER SEQUENCE (в отличие от SELECT setval)
-- не возвращает результат — исполнитель be5:data это требует.
ALTER SEQUENCE file_types_id_seq RESTART WITH 31;