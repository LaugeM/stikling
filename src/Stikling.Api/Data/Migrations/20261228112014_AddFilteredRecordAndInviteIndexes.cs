using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Stikling.Api.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddFilteredRecordAndInviteIndexes : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<Guid>(
                name: "FromPropagationId",
                table: "Records",
                type: "uniqueidentifier",
                nullable: true,
                computedColumnSql: "CASE WHEN [Kind] = N'plants' THEN TRY_CAST(JSON_VALUE([Data], '$.fromPropagationId') AS uniqueidentifier) END",
                stored: true);

            migrationBuilder.AddColumn<Guid>(
                name: "ParentPlantId",
                table: "Records",
                type: "uniqueidentifier",
                nullable: true,
                computedColumnSql: "CASE WHEN [Kind] = N'propagations' THEN TRY_CAST(JSON_VALUE([Data], '$.parentPlantId') AS uniqueidentifier) END",
                stored: true);

            migrationBuilder.AddColumn<Guid>(
                name: "PlantId",
                table: "Records",
                type: "uniqueidentifier",
                nullable: true,
                computedColumnSql: "CASE WHEN [Kind] = N'careLogs' AND [Data] COLLATE Latin1_General_100_CI_AS NOT LIKE N'%\"plantId\"%\"plantId\"%' AND [Data] NOT LIKE N'%\\u00[4567]%' THEN TRY_CAST(JSON_VALUE([Data], '$.plantId') AS uniqueidentifier) END",
                stored: true);

            migrationBuilder.CreateIndex(
                name: "IX_Records_CollectionId_CreatedBy",
                table: "Records",
                columns: new[] { "CollectionId", "CreatedBy" },
                filter: "[CreatedBy] IS NOT NULL");

            migrationBuilder.CreateIndex(
                name: "IX_Records_CollectionId_FromPropagationId",
                table: "Records",
                columns: new[] { "CollectionId", "FromPropagationId" },
                filter: "[Kind] = N'plants' AND [DeletedAt] IS NULL")
                .Annotation("SqlServer:Include", new[] { "DeletedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_Records_CollectionId_ParentPlantId",
                table: "Records",
                columns: new[] { "CollectionId", "ParentPlantId" },
                filter: "[Kind] = N'propagations' AND [DeletedAt] IS NULL")
                .Annotation("SqlServer:Include", new[] { "DeletedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_Records_CollectionId_PlantId",
                table: "Records",
                columns: new[] { "CollectionId", "PlantId" },
                filter: "[Kind] = N'careLogs' AND [DeletedAt] IS NULL")
                .Annotation("SqlServer:Include", new[] { "DeletedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_Invites_UsedBy",
                table: "Invites",
                column: "UsedBy",
                filter: "[UsedBy] IS NOT NULL");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropIndex(
                name: "IX_Records_CollectionId_CreatedBy",
                table: "Records");

            migrationBuilder.DropIndex(
                name: "IX_Records_CollectionId_FromPropagationId",
                table: "Records");

            migrationBuilder.DropIndex(
                name: "IX_Records_CollectionId_ParentPlantId",
                table: "Records");

            migrationBuilder.DropIndex(
                name: "IX_Records_CollectionId_PlantId",
                table: "Records");

            migrationBuilder.DropIndex(
                name: "IX_Invites_UsedBy",
                table: "Invites");

            migrationBuilder.DropColumn(
                name: "FromPropagationId",
                table: "Records");

            migrationBuilder.DropColumn(
                name: "ParentPlantId",
                table: "Records");

            migrationBuilder.DropColumn(
                name: "PlantId",
                table: "Records");
        }
    }
}
