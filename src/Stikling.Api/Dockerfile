# Build from the repository root:
#   docker build -f src/Stikling.Api/Dockerfile .

# The SDK global.json asks for. The API still targets net10.0 and runs on the .NET 10 runtime below.
FROM mcr.microsoft.com/dotnet/sdk:11.0 AS build
WORKDIR /src

# Restore first, so the packages stay cached until the project files change
COPY global.json Directory.Build.props ./
COPY src/Stikling.Api/Stikling.Api.csproj src/Stikling.Api/
COPY src/Stikling.Core/Stikling.Core.csproj src/Stikling.Core/
RUN dotnet restore src/Stikling.Api/Stikling.Api.csproj

COPY src/Stikling.Api/ src/Stikling.Api/
COPY src/Stikling.Core/ src/Stikling.Core/
# The commit, which /health names in its X-Stikling-Commit header and error reports are tagged with. Optional.
ARG SOURCE_REVISION_ID
RUN dotnet publish src/Stikling.Api/Stikling.Api.csproj --configuration Release --no-restore --output /app ${SOURCE_REVISION_ID:+-p:SourceRevisionId=$SOURCE_REVISION_ID}

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
COPY --from=build /app .
USER $APP_UID
EXPOSE 8080

# The image has neither curl nor wget, so bash asks /health/live over a plain TCP connection. It doesn't touch
# the database. Azure Container Apps uses its own probes (infra/resources.bicep) and ignores this.
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /health/live HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && head -n 1 <&3 | grep -q ' 200 '"]

ENTRYPOINT ["dotnet", "Stikling.Api.dll"]
