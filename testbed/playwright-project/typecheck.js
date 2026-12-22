// Minimal tsc --noEmit driver (the tsc CLI is too large for the sandbox's script scanner).
const ts = require('typescript');

const files = process.argv.slice(2);
const options = {
  noEmit: true,
  strict: true,
  target: ts.ScriptTarget.ES2020,
  module: ts.ModuleKind.CommonJS,
  moduleResolution: ts.ModuleResolutionKind.NodeJs,
  esModuleInterop: true,
  skipLibCheck: true,
};

const program = ts.createProgram(files, options);
const diagnostics = ts.getPreEmitDiagnostics(program);

for (const d of diagnostics) {
  const where = d.file && d.start !== undefined
    ? `${d.file.fileName}:${d.file.getLineAndCharacterOfPosition(d.start).line + 1}`
    : 'global';
  console.log(`${where}: TS${d.code}: ${ts.flattenDiagnosticMessageText(d.messageText, ' ')}`);
}
console.log(`TYPECHECK diagnostics=${diagnostics.length} files=${files.length}`);
process.exit(diagnostics.length === 0 ? 0 : 1);
