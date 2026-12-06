using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Stikling.Api.Data.Migrations
{
    /// <summary>
    /// Three things, none of which changes data already stored:
    /// <list type="bullet">
    /// <item><c>Records.SubjectId</c>, a persisted computed column of the record's <c>subjectId</c> with an index,
    /// so the share and public pages find a plant's photos and entries without reading every record's JSON.
    /// SQL Server fills it for every row already there when the column is added.</item>
    /// <item><c>BlobName</c> on <c>PhotoImages</c> and <c>StoredFiles</c>. Null on every row already there, which
    /// means the blob under the name it always had, so images and files sent before keep working.</item>
    /// <item><c>PublicPages.SwapContact</c> gets the 200 characters the API has always held it to. EF calls
    /// this a possible loss of data, but no longer contact could ever be saved.</item>
    /// </list>
    /// </summary>
    public partial class AddSubjectIdAndBlobNames : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "BlobName",
                table: "StoredFiles",
                type: "nvarchar(200)",
                maxLength: 200,
                nullable: true);

            migrationBuilder.AlterColumn<string>(
                name: "SwapContact",
                table: "PublicPages",
                type: "nvarchar(200)",
                maxLength: 200,
                nullable: true,
                oldClrType: typeof(string),
                oldType: "nvarchar(max)",
                oldNullable: true);

            migrationBuilder.AddColumn<string>(
                name: "BlobName",
                table: "PhotoImages",
                type: "nvarchar(200)",
                maxLength: 200,
                nullable: true);

            migrationBuilder.AddColumn<Guid>(
                name: "SubjectId",
                table: "Records",
                type: "uniqueidentifier",
                nullable: true,
                computedColumnSql: "TRY_CAST(JSON_VALUE([Data], '$.subjectId') AS uniqueidentifier)",
                stored: true);

            migrationBuilder.CreateIndex(
                name: "IX_Records_CollectionId_Kind_SubjectId",
                table: "Records",
                columns: new[] { "CollectionId", "Kind", "SubjectId" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "IX_Records_CollectionId_Kind_SubjectId",
                table: "Records");

            migrationBuilder.DropColumn(
                name: "SubjectId",
                table: "Records");

            migrationBuilder.DropColumn(
                name: "BlobName",
                table: "StoredFiles");

            migrationBuilder.DropColumn(
                name: "BlobName",
                table: "PhotoImages");

            migrationBuilder.AlterColumn<string>(
                name: "SwapContact",
                table: "PublicPages",
                type: "nvarchar(max)",
                nullable: true,
                oldClrType: typeof(string),
                oldType: "nvarchar(200)",
                oldMaxLength: 200,
                oldNullable: true);
        }
    }
}
