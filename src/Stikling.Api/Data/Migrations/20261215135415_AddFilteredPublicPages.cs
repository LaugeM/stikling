using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Stikling.Api.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddFilteredPublicPages : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "FilteredPublicPages",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "uniqueidentifier", nullable: false),
                    Token = table.Column<string>(type: "nvarchar(40)", maxLength: 40, nullable: false, collation: "Latin1_General_100_BIN2"),
                    CollectionId = table.Column<Guid>(type: "uniqueidentifier", nullable: false),
                    CreatedBy = table.Column<Guid>(type: "uniqueidentifier", nullable: true),
                    CreatedAt = table.Column<DateTimeOffset>(type: "datetimeoffset", nullable: false),
                    UpdatedAt = table.Column<DateTimeOffset>(type: "datetimeoffset", nullable: false),
                    TurnedOffAt = table.Column<DateTimeOffset>(type: "datetimeoffset", nullable: true),
                    FilterKind = table.Column<string>(type: "nvarchar(20)", maxLength: 20, nullable: false),
                    FilterValue = table.Column<string>(type: "nvarchar(100)", maxLength: 100, nullable: true),
                    Title = table.Column<string>(type: "nvarchar(80)", maxLength: 80, nullable: true),
                    Line = table.Column<string>(type: "nvarchar(200)", maxLength: 200, nullable: true),
                    Layout = table.Column<string>(type: "nvarchar(20)", maxLength: 20, nullable: false, defaultValue: "Shelves"),
                    Order = table.Column<string>(type: "nvarchar(20)", maxLength: 20, nullable: false, defaultValue: "Newest"),
                    ShowPropagations = table.Column<bool>(type: "bit", nullable: false, defaultValue: true),
                    ShowStories = table.Column<bool>(type: "bit", nullable: false),
                    Searchable = table.Column<bool>(type: "bit", nullable: false),
                    Language = table.Column<string>(type: "nvarchar(10)", maxLength: 10, nullable: false),
                    TimeZone = table.Column<string>(type: "nvarchar(100)", maxLength: 100, nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_FilteredPublicPages", x => x.Id);
                    table.ForeignKey(
                        name: "FK_FilteredPublicPages_Collections_CollectionId",
                        column: x => x.CollectionId,
                        principalTable: "Collections",
                        principalColumn: "Id",
                        onDelete: ReferentialAction.Cascade);
                    table.ForeignKey(
                        name: "FK_FilteredPublicPages_People_CreatedBy",
                        column: x => x.CreatedBy,
                        principalTable: "People",
                        principalColumn: "Id",
                        onDelete: ReferentialAction.SetNull);
                });

            migrationBuilder.CreateIndex(
                name: "IX_FilteredPublicPages_CollectionId_FilterKind",
                table: "FilteredPublicPages",
                columns: new[] { "CollectionId", "FilterKind" });

            migrationBuilder.CreateIndex(
                name: "IX_FilteredPublicPages_CollectionId_TurnedOffAt",
                table: "FilteredPublicPages",
                columns: new[] { "CollectionId", "TurnedOffAt" });

            migrationBuilder.CreateIndex(
                name: "IX_FilteredPublicPages_CreatedBy_CreatedAt",
                table: "FilteredPublicPages",
                columns: new[] { "CreatedBy", "CreatedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_FilteredPublicPages_Token",
                table: "FilteredPublicPages",
                column: "Token",
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "FilteredPublicPages");
        }
    }
}
