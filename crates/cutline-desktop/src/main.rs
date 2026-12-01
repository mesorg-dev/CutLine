#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod app;
mod audio_player;
mod editor_view;
mod effects_store;
mod export_dialog;
mod inspector_pane;
mod media;
mod projects_view;
mod renderer;
mod storage;
mod theme;
mod timeline_pane;

use std::fs;
use std::sync::Arc;

use app::CutlineApp;
use eframe::egui_wgpu::{WgpuConfiguration, WgpuSetup};
use storage::{ensure_data_dirs, logs_dir};

fn install_panic_hook() {
    let default_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let log_dir = logs_dir();
        let _ = fs::create_dir_all(&log_dir);
        let crash_path = log_dir.join("crash_latest.txt");

        let location = info
            .location()
            .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
            .unwrap_or_else(|| "unknown".to_string());
        let payload = if let Some(s) = info.payload().downcast_ref::<&str>() {
            (*s).to_string()
        } else if let Some(s) = info.payload().downcast_ref::<String>() {
            s.clone()
        } else {
            "non-string panic payload".to_string()
        };

        let backtrace = std::backtrace::Backtrace::force_capture();
        let report = format!(
            "Cutline Desktop Crash Report\nLocation: {location}\nMessage: {payload}\n\nBacktrace:\n{backtrace}\n"
        );
        let _ = fs::write(&crash_path, report);

        default_hook(info);
    }));
}

fn select_safe_wgpu_backends() -> wgpu::Backends {
    if cfg!(target_os = "windows") {
        // Probe DX12 first without initializing Vulkan, avoiding crashes in third-party
        // Vulkan capture layers (e.g. TikTok LIVE Studio / OBS graphics-hook64.dll).
        let mut dx12_desc = wgpu::InstanceDescriptor::new_without_display_handle();
        dx12_desc.backends = wgpu::Backends::DX12;
        let dx12_instance = wgpu::Instance::new(dx12_desc);
        if !pollster::block_on(dx12_instance.enumerate_adapters(wgpu::Backends::DX12)).is_empty() {
            return wgpu::Backends::DX12;
        }
    }
    wgpu::Backends::DX12 | wgpu::Backends::GL | wgpu::Backends::VULKAN
}

fn build_wgpu_configuration() -> WgpuConfiguration {
    let mut config = WgpuConfiguration::default();
    let backends = select_safe_wgpu_backends();
    if let WgpuSetup::CreateNew(ref mut create_new) = config.wgpu_setup {
        create_new.instance_descriptor.backends = backends;
        create_new.device_descriptor = Arc::new(|adapter| {
            let adapter_limits = adapter.limits();
            let fallback_limits = wgpu::Limits::downlevel_webgl2_defaults();
            let required_limits = if adapter_limits.max_texture_dimension_2d >= 2048 {
                wgpu::Limits::downlevel_defaults().using_resolution(adapter_limits)
            } else {
                fallback_limits
            };
            wgpu::DeviceDescriptor {
                label: Some("cutline_desktop_device"),
                required_features: wgpu::Features::empty(),
                required_limits,
                memory_hints: wgpu::MemoryHints::Performance,
                ..Default::default()
            }
        });
    }
    config
}

fn main() -> eframe::Result {
    ensure_data_dirs();
    install_panic_hook();

    let native_options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default()
            .with_title("Cutline")
            .with_inner_size([1280.0, 800.0])
            .with_min_inner_size([960.0, 620.0]),
        wgpu_options: build_wgpu_configuration(),
        ..Default::default()
    };

    eframe::run_native(
        "Cutline",
        native_options,
        Box::new(|cc| Ok(Box::new(CutlineApp::new(cc)))),
    )
}
