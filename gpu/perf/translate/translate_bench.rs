// SPDX-License-Identifier: GPL-3.0-or-later
//! Times Library::parse + compute-pipeline compiles over every metallib under a directory.
use metal2vulkan::device::{Device, DeviceDescription};
use metal2vulkan::library::Library;
use metal2vulkan::pipeline::{ComputePipelineDescriptor, FunctionDescriptor, StageSource};
use metal2vulkan::Budget;
use std::time::Instant;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let dir = &args[1];
    let profile = &args[2];
    let rounds: usize = args.get(3).map(|s| s.parse().unwrap()).unwrap_or(5);
    let json = std::fs::read_to_string(profile).unwrap();
    let device = Device::from_queries(DeviceDescription::from_khronos_json(&json, None).unwrap()).unwrap();
    let mut files: Vec<_> = std::fs::read_dir(dir).unwrap().map(|e| e.unwrap().path()).collect();
    files.sort();
    let libs: Vec<Vec<u8>> = files.iter().map(|p| std::fs::read(p).unwrap()).collect();
    let budget = Budget::standard();
    let mut best = f64::MAX;
    let mut all = vec![];
    for _ in 0..rounds {
        let t = Instant::now();
        let (mut ok, mut words) = (0usize, 0usize);
        for bytes in &libs {
            let Ok(lib) = Library::parse(bytes) else { continue };
            let names: Vec<String> = lib.functions().map(|f| f.name.to_string()).collect();
            for n in names {
                let Ok(f) = lib.function(&n) else { continue };
                let d = ComputePipelineDescriptor::new(StageSource::Function(FunctionDescriptor::new(f)));
                if let Ok(p) = device.compile_compute_pipeline(&d, &budget) {
                    ok += 1;
                    words += p.stage.spirv.len();
                }
            }
        }
        let ms = t.elapsed().as_secs_f64() * 1e3;
        best = best.min(ms);
        all.push(ms);
        eprintln!("round: {ms:.1} ms, {ok} pipelines, {words} words");
    }
    all.sort_by(|a, b| a.partial_cmp(b).unwrap());
    println!("best {best:.1} ms median {:.1} ms", all[all.len() / 2]);
}
