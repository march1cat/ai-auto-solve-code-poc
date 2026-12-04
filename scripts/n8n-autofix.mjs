#!/usr/bin/env node
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

function parseArgs(argv) {
  const [command, ...rest] = argv;
  const options = {};
  for (let i = 0; i < rest.length; i += 1) {
    const token = rest[i];
    if (!token.startsWith('--')) continue;
    const key = token.slice(2);
    const next = rest[i + 1];
    if (next !== undefined && !next.startsWith('--')) {
      options[key] = next;
      i += 1;
    } else {
      options[key] = 'true';
    }
  }
  return { command, options };
}

function outputJson(payload) {
  process.stdout.write(`${JSON.stringify(payload)}\n`);
}

function readTextIfExists(filePath, maxChars = 120000) {
  if (!fs.existsSync(filePath)) return '';
  const content = fs.readFileSync(filePath, 'utf8');
  return content.length > maxChars ? `${content.slice(0, maxChars)}\n/* ...truncated... */` : content;
}

function extractChapterCode(errorText) {
  const match = String(errorText || '').match(/chapter\s+([A-Za-z0-9_-]+)/i)
    || String(errorText || '').match(/[?&]ch=([A-Za-z0-9_-]+)/i);
  return match ? match[1] : '1';
}

function resolveSourceTemplate(applicationYml, yamlKey, envName, fallbackTemplate) {
  if (process.env[envName]) return process.env[envName];
  const regex = new RegExp(`^\\s*${yamlKey}:\\s*(.+?)\\s*$`, 'm');
  const match = String(applicationYml || '').match(regex);
  if (!match) return fallbackTemplate;
  let value = match[1].trim().replace(/^['"]|['"]$/g, '');
  const placeholderMatch = value.match(/^\$\{([A-Za-z0-9_]+):(.*)\}$/);
  if (placeholderMatch) {
    const [, key, defaultVal] = placeholderMatch;
    value = process.env[key] || defaultVal;
  }
  return value || fallbackTemplate;
}

function handleReadContext(options) {
  const repoDir = path.resolve(options.repo || process.cwd());
  const bookCode = String(options['book-code'] || '').trim();
  const errorText = options['error-base64']
    ? Buffer.from(options['error-base64'], 'base64').toString('utf8')
    : String(options.error || '');
  const chapterCode = extractChapterCode(errorText);

  const comicServicePath = path.join(repoDir, 'src/main/java/ind/ec/comic/service/ComicService.java');
  const applicationYmlPath = path.join(repoDir, 'src/main/resources/application.yml');
  const comicServiceTestPath = path.join(repoDir, 'src/test/java/ind/ec/comic/service/ComicServiceTest.java');

  const applicationYml = readTextIfExists(applicationYmlPath, 20000);
  const bookTemplate = resolveSourceTemplate(
    applicationYml,
    'book-url',
    'COMIC_BOOK_URL',
    'https://source.example.com/html/{bookCode}.html',
  );
  const readerTemplate = resolveSourceTemplate(
    applicationYml,
    'reader-url',
    'COMIC_READER_URL',
    'https://source.example.com/online/new-{bookCode}.html?ch={chapterCode}',
  );
  const readerFallbackTemplate = resolveSourceTemplate(
    applicationYml,
    'reader-fallback-url',
    'COMIC_READER_FALLBACK_URL',
    'https://fallback.example.com/online/new-{bookCode}.html?ch={chapterCode}',
  );

  const fillTemplate = (tpl) => tpl
    .replaceAll('{bookCode}', encodeURIComponent(bookCode))
    .replaceAll('{chapterCode}', encodeURIComponent(chapterCode));

  outputJson({
    ok: true,
    repoDir,
    bookCode,
    chapterCode,
    bookUrl: fillTemplate(bookTemplate),
    readerUrl: fillTemplate(readerTemplate),
    readerFallbackUrl: fillTemplate(readerFallbackTemplate),
    comicServiceSource: readTextIfExists(comicServicePath, 90000),
    applicationYml,
    comicServiceTestSource: readTextIfExists(comicServiceTestPath, 40000),
  });
}

function isAllowedRelativePath(relPath) {
  const normalized = String(relPath || '').replace(/\\/g, '/').replace(/^\.\//, '');
  if (!normalized || normalized.startsWith('/') || normalized.includes('..')) {
    return false;
  }
  return (
    normalized.startsWith('src/main/') ||
    normalized.startsWith('src/test/') ||
    normalized === 'pom.xml'
  );
}

function applySingleEdit(content, search, replace) {
  if (typeof search !== 'string' || search.length === 0) {
    throw new Error('Edit search text must be a non-empty string');
  }
  if (typeof replace !== 'string') {
    throw new Error('Edit replace text must be a string');
  }
  if (content.includes(search)) {
    return content.replace(search, () => replace);
  }
  const usesCrlf = content.includes('\r\n');
  const normalizedContent = content.replace(/\r\n/g, '\n');
  const normalizedSearch = search.replace(/\r\n/g, '\n');
  const normalizedReplace = replace.replace(/\r\n/g, '\n');
  if (!normalizedContent.includes(normalizedSearch)) {
    throw new Error(`Search block not found in file (snippet: ${normalizedSearch.slice(0, 120)})`);
  }
  const updated = normalizedContent.replace(normalizedSearch, () => normalizedReplace);
  return usesCrlf ? updated.replace(/\n/g, '\r\n') : updated;
}

function findBinUnderDir(rootDir, binaryNames, maxDepth = 3) {
  if (!rootDir || !fs.existsSync(rootDir)) return null;
  const queue = [{ dir: rootDir, depth: 0 }];
  while (queue.length > 0) {
    const { dir, depth } = queue.shift();
    for (const binName of binaryNames) {
      const candidate = path.join(dir, 'bin', binName);
      if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
        return { homeDir: dir, binDir: path.join(dir, 'bin'), binPath: candidate };
      }
    }
    if (depth >= maxDepth) continue;
    let entries = [];
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      if (entry.isDirectory() && !entry.name.startsWith('.')) {
        queue.push({ dir: path.join(dir, entry.name), depth: depth + 1 });
      }
    }
  }
  return null;
}

function resolveJavaAndMavenEnv(toolsDir) {
  const env = { ...process.env };
  const isWin = process.platform === 'win32';
  const javaBins = isWin ? ['java.exe', 'java'] : ['java'];
  const mvnBins = isWin ? ['mvn.cmd', 'mvn.bat', 'mvn'] : ['mvn'];

  const jdk = findBinUnderDir(toolsDir, javaBins, 3);
  const maven = findBinUnderDir(toolsDir, mvnBins, 3);

  const extraPaths = [];
  if (jdk) {
    env.JAVA_HOME = jdk.homeDir;
    extraPaths.push(jdk.binDir);
  }
  if (maven) {
    env.MAVEN_HOME = maven.homeDir;
    extraPaths.push(maven.binDir);
  }
  if (extraPaths.length > 0) {
    env.PATH = `${extraPaths.join(path.delimiter)}${path.delimiter}${env.PATH || ''}`;
  }

  return {
    env,
    mvnCommand: maven ? maven.binPath : 'mvn',
    discovered: {
      toolsDir,
      javaHome: jdk ? jdk.homeDir : (env.JAVA_HOME || null),
      mvnPath: maven ? maven.binPath : 'mvn',
    },
  };
}

function runCmd(cmd, args, cwd, env, timeoutMs = 300000) {
  const res = spawnSync(cmd, args, {
    cwd,
    env,
    encoding: 'utf8',
    timeout: timeoutMs,
    maxBuffer: 10 * 1024 * 1024,
    shell: process.platform === 'win32',
  });
  const combined = `${res.stdout || ''}\n${res.stderr || ''}`.trim();
  const tail = combined.length > 4000 ? combined.slice(-4000) : combined;
  return {
    ok: res.status === 0 && !res.error,
    status: res.status,
    error: res.error ? res.error.message : null,
    outputTail: tail,
  };
}

function findBuiltJar(repoDir) {
  const targetDir = path.join(repoDir, 'target');
  if (!fs.existsSync(targetDir)) return null;
  const jars = fs.readdirSync(targetDir)
    .filter((name) => name.endsWith('.jar') && !name.endsWith('.jar.original'))
    .map((name) => path.join(targetDir, name));
  return jars.length > 0 ? jars[0] : null;
}

function handleApplyAndBuild(options, { runBuild = true } = {}) {
  const repoDir = path.resolve(options.repo || process.cwd());
  const toolsDir = options['tools-dir'] ? path.resolve(options['tools-dir']) : '/java_tools';
  const dryRun = options['dry-run'] === 'true';

  let edits;
  try {
    const rawJson = options['edits-base64']
      ? Buffer.from(options['edits-base64'], 'base64').toString('utf8')
      : String(options.edits || '[]');
    edits = JSON.parse(rawJson);
  } catch (err) {
    outputJson({
      applied: false,
      rolledBack: false,
      stage: 'parse-edits',
      error: `Invalid edits JSON: ${err instanceof Error ? err.message : String(err)}`,
    });
    return;
  }

  if (!Array.isArray(edits) || edits.length === 0) {
    outputJson({
      applied: false,
      rolledBack: false,
      stage: 'validate-edits',
      error: 'No edits provided',
    });
    return;
  }

  const changedFiles = new Set();
  const failedEdits = [];

  for (const edit of edits) {
    const relPath = String(edit?.filePath || '').replace(/\\/g, '/').replace(/^\.\//, '');
    try {
      if (!isAllowedRelativePath(relPath)) {
        throw new Error(`Disallowed filePath: ${relPath}`);
      }
      const absPath = path.resolve(repoDir, relPath);
      if (!absPath.startsWith(repoDir + path.sep)) {
        throw new Error(`Path escapes repository root: ${relPath}`);
      }
      if (!fs.existsSync(absPath)) {
        throw new Error(`Target file does not exist: ${relPath}`);
      }
      const currentContent = fs.readFileSync(absPath, 'utf8');
      const nextContent = applySingleEdit(currentContent, edit.search, edit.replace);
      if (!dryRun) {
        fs.writeFileSync(absPath, nextContent, 'utf8');
      }
      changedFiles.add(relPath);
    } catch (err) {
      failedEdits.push({
        filePath: relPath,
        error: err instanceof Error ? err.message : String(err),
      });
    }
  }

  if (changedFiles.size === 0) {
    outputJson({
      applied: false,
      rolledBack: false,
      stage: 'apply-edits',
      failedEdits,
      error: failedEdits[0]?.error || 'No edits could be applied',
    });
    return;
  }

  if (!runBuild) {
    outputJson({
      applied: true,
      dryRun,
      rolledBack: false,
      stage: 'done',
      changedFiles: Array.from(changedFiles),
      failedEdits,
    });
    return;
  }

  const { env, mvnCommand, discovered } = resolveJavaAndMavenEnv(toolsDir);

  if (dryRun) {
    outputJson({
      applied: true,
      dryRun: true,
      changedFiles: Array.from(changedFiles),
      failedEdits,
      tooling: discovered,
    });
    return;
  }

  const testResult = runCmd(mvnCommand, ['test'], repoDir, env, 300000);
  if (!testResult.ok) {
    outputJson({
      applied: true,
      testPassed: false,
      rebuilt: false,
      rolledBack: false,
      stage: 'mvn-test',
      changedFiles: Array.from(changedFiles),
      failedEdits,
      tooling: discovered,
      error: testResult.error || `mvn test exited with status ${testResult.status}`,
      testOutput: testResult.outputTail,
    });
    return;
  }

  const packageResult = runCmd(mvnCommand, ['-DskipTests', 'package'], repoDir, env, 300000);
  if (!packageResult.ok) {
    outputJson({
      applied: true,
      testPassed: true,
      rebuilt: false,
      rolledBack: false,
      stage: 'mvn-package',
      changedFiles: Array.from(changedFiles),
      failedEdits,
      tooling: discovered,
      error: packageResult.error || `mvn package exited with status ${packageResult.status}`,
      packageOutput: packageResult.outputTail,
    });
    return;
  }

  const jarPath = findBuiltJar(repoDir);
  outputJson({
    applied: true,
    testPassed: true,
    rebuilt: true,
    rolledBack: false,
    stage: 'done',
    changedFiles: Array.from(changedFiles),
    failedEdits,
    jarPath,
    tooling: discovered,
    testOutput: testResult.outputTail,
    packageOutput: packageResult.outputTail,
  });
}

function main() {
  const { command, options } = parseArgs(process.argv.slice(2));
  if (command === 'read-context') {
    handleReadContext(options);
    return;
  }
  if (command === 'apply-only') {
    handleApplyAndBuild(options, { runBuild: false });
    return;
  }
  if (command === 'apply-and-build' || command === 'apply-and-deploy') {
    handleApplyAndBuild(options, { runBuild: true });
    return;
  }
  outputJson({
    ok: false,
    error: `Unknown command: ${command || '(none)'}. Expected 'read-context', 'apply-only', or 'apply-and-build'.`,
  });
  process.exitCode = 1;
}

try {
  main();
} catch (err) {
  outputJson({
    ok: false,
    error: err instanceof Error ? err.message : String(err),
  });
  process.exitCode = 1;
}
