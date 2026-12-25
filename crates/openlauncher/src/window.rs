//! Opens OpenLauncher's windows with whatever this PC can draw with.
//!
//! OpenGL comes first. Virtual machines (Hyper-V), some remote desktops and PCs without a graphics driver only have the
//! OpenGL 1.1 that is part of Windows, and egui needs 2.0. There the window is drawn with Direct3D 12 by the software
//! renderer that Windows 10 and 11 bring along (WARP), which needs no card and no driver. The graphics card's own
//! Direct3D 12 comes last: AMD's driver keeps a whole CPU core busy with it, even while the window stands still (seen
//! with a Radeon RX 6700 XT, whatever the present mode and frame latency). `--graphics` picks one by hand, for a PC
//! whose driver opens a window but draws it wrong.

use std::cell::RefCell;
use std::panic::{catch_unwind, resume_unwind, AssertUnwindSafe};
use std::path::Path;
use std::rc::Rc;

use anyhow::{anyhow, bail, Result};
use clap::ValueEnum;

/// The choice made with `--graphics`, for this process and the windows it opens (the Backup Editor is a process of its own).
const ENV: &str = "OPENLAUNCHER_GRAPHICS";

/// What to draw windows with.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, ValueEnum)]
pub enum Graphics {
    /// The first one below that works
    #[default]
    Auto,
    /// OpenGL 2.0 or newer
    Opengl,
    /// Direct3D 12 without a graphics card: works on every Windows 10 and 11
    Software,
    /// Direct3D 12 on the graphics card
    Direct3d,
    /// For testing: Auto on a PC that only has Windows' own OpenGL 1.1
    #[value(hide = true)]
    NoOpengl,
}

/// One way to draw a window.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Way {
    OpenGl {
        basic: bool,
    },
    #[cfg(windows)]
    Direct3d {
        software: bool,
    },
}

impl Graphics {
    /// In the order they're tried.
    fn ways(self) -> Vec<Way> {
        #[cfg(windows)]
        let direct3d = |software| Way::Direct3d { software };
        match self {
            #[cfg(windows)]
            Graphics::Auto => vec![
                Way::OpenGl { basic: false },
                direct3d(true),
                direct3d(false),
            ],
            #[cfg(windows)]
            Graphics::NoOpengl => {
                vec![Way::OpenGl { basic: true }, direct3d(true), direct3d(false)]
            }
            #[cfg(windows)]
            Graphics::Direct3d => vec![direct3d(false)],
            #[cfg(windows)]
            Graphics::Software => vec![direct3d(true)],
            _ => vec![Way::OpenGl {
                basic: self == Graphics::NoOpengl,
            }],
        }
    }
}

impl Way {
    fn name(self) -> &'static str {
        match self {
            Way::OpenGl { .. } => "OpenGL",
            #[cfg(windows)]
            Way::Direct3d { software: false } => "Direct3D 12",
            #[cfg(windows)]
            Way::Direct3d { software: true } => "Direct3D 12 without a graphics card",
        }
    }

    fn options(self, viewport: egui::ViewportBuilder) -> eframe::NativeOptions {
        let options = eframe::NativeOptions {
            viewport,
            ..Default::default()
        };
        match self {
            Way::OpenGl { basic } => eframe::NativeOptions {
                renderer: eframe::Renderer::Glow,
                hardware_acceleration: if basic {
                    eframe::HardwareAcceleration::Off
                } else {
                    eframe::HardwareAcceleration::Preferred
                },
                ..options
            },
            #[cfg(windows)]
            Way::Direct3d { software } => eframe::NativeOptions {
                renderer: eframe::Renderer::Wgpu,
                wgpu_options: direct3d(software),
                ..options
            },
        }
    }
}

#[cfg(windows)]
fn direct3d(software: bool) -> eframe::egui_wgpu::WgpuConfiguration {
    use eframe::egui_wgpu::{WgpuConfiguration, WgpuSetup, WgpuSetupCreateNew};
    use std::sync::Arc;

    let mut setup = WgpuSetupCreateNew {
        native_adapter_selector: Some(Arc::new(move |adapters, surface| {
            adapters
                .iter()
                .filter(|a| surface.is_none_or(|s| a.is_surface_supported(s)))
                .filter(|a| !software || a.get_info().device_type == wgpu::DeviceType::Cpu)
                .min_by_key(|a| rank(a.get_info().device_type))
                .cloned()
                .ok_or_else(|| "Windows offers no Direct3D 12 device".to_string())
        })),
        ..Default::default()
    };
    setup.instance_descriptor.backends = wgpu::Backends::DX12;
    WgpuConfiguration {
        wgpu_setup: WgpuSetup::CreateNew(setup),
        ..Default::default()
    }
}

#[cfg(windows)]
fn rank(device: wgpu::DeviceType) -> u8 {
    match device {
        wgpu::DeviceType::DiscreteGpu => 0,
        wgpu::DeviceType::IntegratedGpu => 1,
        wgpu::DeviceType::VirtualGpu => 2,
        wgpu::DeviceType::Other => 3,
        wgpu::DeviceType::Cpu => 4,
    }
}

/// Remember a `--graphics` choice, also for the processes started from this one.
pub fn choose(graphics: Graphics) {
    if let Some(v) = graphics.to_possible_value() {
        std::env::set_var(ENV, v.get_name());
    }
}

fn chosen() -> Graphics {
    std::env::var(ENV)
        .ok()
        .and_then(|v| Graphics::from_str(&v, true).ok())
        .unwrap_or_default()
}

/// What draws the window, for the Activity log. `None`: OpenGL, nothing to say.
fn describe(way: Way, cc: &eframe::CreationContext<'_>) -> Option<String> {
    #[cfg(windows)]
    if let Way::Direct3d { .. } = way {
        let device = cc
            .wgpu_render_state
            .as_ref()
            .map(|r| r.adapter.get_info().name)
            .unwrap_or_default();
        return Some(match chosen() {
            Graphics::Auto | Graphics::NoOpengl => {
                format!("No OpenGL 2.0 here: window drawn with Direct3D 12 ({device})")
            }
            _ => format!("Window drawn with Direct3D 12 ({device})"),
        });
    }
    let _ = (way, cc);
    None
}

/// Open a window and run it until it's closed. `make` gets a line for the log when the window isn't drawn with OpenGL.
pub fn open<A, F>(title: &str, viewport: egui::ViewportBuilder, make: F) -> Result<()>
where
    A: eframe::App + 'static,
    F: FnOnce(&eframe::CreationContext<'_>, Option<String>) -> A + 'static,
{
    // Still there after a failed attempt: the window never got as far as making its contents, so the next way can.
    let make = Rc::new(RefCell::new(Some(make)));
    let mut problems: Vec<String> = Vec::new();
    for way in chosen().ways() {
        let make_here = Rc::clone(&make);
        let options = way.options(viewport.clone());
        // Where no pixel format fits at all, the OpenGL library panics instead of returning an error
        let run = catch_unwind(AssertUnwindSafe(|| {
            eframe::run_native(
                title,
                options,
                Box::new(move |cc| {
                    let make = make_here
                        .borrow_mut()
                        .take()
                        .ok_or("the window was already made")?;
                    Ok(Box::new(make(cc, describe(way, cc))))
                }),
            )
        }));
        let made = make.borrow().is_none();
        match run {
            Ok(Ok(())) => return Ok(()),
            Ok(Err(e)) if made => return Err(anyhow!("{}: {e}", way.name())),
            Ok(Err(e)) => problems.push(format!("{}: {e}", way.name())),
            Err(panic) if made => resume_unwind(panic),
            Err(panic) => problems.push(format!("{}: {}", way.name(), panic_text(&*panic))),
        }
    }
    bail!("Windows can't draw the window. {}", problems.join("; "))
}

fn panic_text(panic: &(dyn std::any::Any + Send)) -> String {
    let text = panic
        .downcast_ref::<String>()
        .cloned()
        .or_else(|| panic.downcast_ref::<&str>().map(|s| s.to_string()));
    text.unwrap_or_else(|| "it failed without saying why".to_string())
}

/// A start by double-click has no console: say why there is no window. Not during an update, where the launcher that
/// started this one is waiting for it to end so it can put the old version back.
pub fn report_failure(root: &Path, what: &str, error: &anyhow::Error) {
    eprintln!("{what} failed: {error:#}");
    if root.join(ocm_core::self_update::WORK_DIR).exists() {
        return;
    }
    let text = format!(
        "{what} couldn't open its window.\n\n{error:#}\n\nPlease report this: https://github.com/shamair28/OpenCAFDMap/issues"
    );
    // On a thread of its own: the message that ended the window's thread would close the dialog at once
    let title = what.to_string();
    let _ = std::thread::spawn(move || {
        rfd::MessageDialog::new()
            .set_level(rfd::MessageLevel::Error)
            .set_title(title)
            .set_description(text)
            .show();
    })
    .join();
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn opengl_first_then_software_then_direct3d() {
        let names: Vec<_> = Graphics::Auto.ways().into_iter().map(Way::name).collect();
        assert_eq!(
            names,
            [
                "OpenGL",
                "Direct3D 12 without a graphics card",
                "Direct3D 12"
            ]
        );
        assert_eq!(
            Graphics::Software.ways(),
            [Way::Direct3d { software: true }]
        );
        assert_eq!(Graphics::Opengl.ways(), [Way::OpenGl { basic: false }]);
    }

    /// The fallback is there for PCs without a graphics card: Windows' software renderer must be found and usable.
    #[test]
    fn windows_software_renderer_is_available() {
        let setup = match direct3d(true).wgpu_setup {
            eframe::egui_wgpu::WgpuSetup::CreateNew(s) => s,
            _ => unreachable!(),
        };
        let instance = wgpu::Instance::new(&setup.instance_descriptor);
        let adapters = instance.enumerate_adapters(wgpu::Backends::DX12);
        let adapter = setup.native_adapter_selector.as_ref().unwrap()(&adapters, None).unwrap();
        assert_eq!(adapter.get_info().device_type, wgpu::DeviceType::Cpu);
        pollster::block_on(adapter.request_device(&(setup.device_descriptor)(&adapter), None))
            .unwrap();
    }
}
