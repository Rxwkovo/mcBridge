import { execFileSync } from 'node:child_process';
import fs from 'node:fs/promises';
import path from 'node:path';

export async function buildLeaseFixture({repo, java, original, server, results, jar}) {
	const classes=path.join(results,'lease-fixture-classes');
	const source=path.join(repo,'scripts/v11b-recipes/fixture');
	await fs.mkdir(path.join(classes,'META-INF'),{recursive:true});
	await fs.copyFile(path.join(source,'neoforge.mods.toml'),path.join(classes,'META-INF/neoforge.mods.toml'));
	const libraries=[
		'net/neoforged/bus/8.0.5/bus-8.0.5.jar',
		'net/neoforged/fancymodloader/loader/4.0.43/loader-4.0.43.jar',
		'net/neoforged/neoforge/21.1.248/neoforge-21.1.248-universal.jar',
	].map(name=>path.join(original,'libraries',name));
	const bin=path.dirname(java);
	execFileSync(path.join(bin,'javac.exe'),['-proc:none','-classpath',[jar,...libraries].join(path.delimiter),
		'-d',classes,path.join(source,'LogisticsLeaseFixture.java')],{windowsHide:true,stdio:'pipe'});
	const artifact=path.join(server,'mods/mechagent-f-lease-fixture.jar');
	execFileSync(path.join(bin,'jar.exe'),['--create','--file',artifact,'-C',classes,'.'],{windowsHide:true,stdio:'pipe'});
	return artifact;
}
