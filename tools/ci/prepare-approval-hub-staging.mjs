#!/usr/bin/env node
// Local artifact preparation ONLY. No Firebase CLI, credentials, network or deploy.
import { execFileSync } from 'node:child_process'
import { mkdtempSync,mkdirSync,writeFileSync,readFileSync } from 'node:fs'
import { join,dirname } from 'node:path'
import { tmpdir } from 'node:os'
import { fileURLToPath } from 'node:url'
const root=fileURLToPath(new URL('../../',import.meta.url))
const args=process.argv.slice(2)
if(args.length!==2||args[0]!=='--project'||args[1]!=='bikepart-staging-97'){
  console.error('Refused: explicit bikepart-staging-97 only. This prepares local files, never deploys.');process.exit(2)
}
const git=(...args)=>execFileSync('git',args,{cwd:root,maxBuffer:16*1024*1024})
const commit=git('rev-parse','HEAD').toString().trim()
const dirty=git('status','--porcelain','--untracked-files=no','--','functions/src','functions/package.json','functions/package-lock.json').toString().trim()
if(dirty){console.error('Refused: commit approval hub Functions source changes first.');process.exit(2)}
const paths=git('ls-tree','-r','--name-only','-z',commit,'functions/src','functions/package.json','functions/package-lock.json').toString().split('\0').filter(Boolean)
if(!paths.includes('functions/src/approval-hub-staging-entry.mjs'))throw new Error('Missing reviewed staging entry')
const out=mkdtempSync(join(tmpdir(),'bikepart-approval-hub-staging-'))
for(const path of paths){
  // Only committed code, package metadata and lockfile; never untracked .env,
  // downloaded key files, node_modules or the synthetic emulator harness.
  if(!/^functions\/(?:src\/[A-Za-z0-9_.\/-]+|package(?:-lock)?\.json)$/.test(path)||path.split('/').some(part=>part==='..'||part.startsWith('.')))throw new Error('Unexpected tracked path')
  const target=join(out,path);mkdirSync(dirname(target),{recursive:true});writeFileSync(target,git('show',`${commit}:${path}`))
}
const packagePath=join(out,'functions/package.json'),pkg=JSON.parse(readFileSync(packagePath,'utf8'))
pkg.main='src/approval-hub-staging-entry.mjs'
writeFileSync(packagePath,JSON.stringify(pkg,null,2)+'\n')
writeFileSync(join(out,'firebase.json'),JSON.stringify({functions:[{source:'functions',codebase:'approval-hub-staging',runtime:'nodejs22',ignore:['node_modules','*-debug.log']}]},null,2)+'\n')
writeFileSync(join(out,'BUILD_PROVENANCE.json'),JSON.stringify({commit,project:'bikepart-staging-97',codebase:'approval-hub-staging',activationDefault:false,notificationsDefault:false,grantWriterProtocol:1,revisionlessTransitionDefault:false,legacyRulesCutoverRequired:true,deployed:false},null,2)+'\n')
console.log(JSON.stringify({localArtifact:out,commit,project:'bikepart-staging-97',deployed:false}))
