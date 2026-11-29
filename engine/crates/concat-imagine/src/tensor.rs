// SPDX-License-Identifier: AGPL-3.0-or-later

//! Sessions and tensors, in whichever number type a graph asks for.
//!
//! The models come as fp16 graphs for some parts and fp32 for others, and a
//! re-export may change which: so a graph's own inputs say what they want
//! and the values are made to fit, and what comes back is read as `f32`
//! whatever it was computed in.

use std::path::Path;

use ort::session::{Session, SessionInputValue};
use ort::value::{DynValue, Tensor, TensorElementType, ValueType};

/// A session on the CPU, built the way the engine's other models are: no
/// arena and no memory pattern (both hold memory after the run), read
/// straight from the file, on at most `threads` threads.
pub(crate) fn session(path: &Path, threads: usize) -> Result<Session, String> {
    if !path.is_file() {
        return Err(format!("{} is missing", path.display()));
    }
    concat_vision::runtime::ready()?;
    let mut builder = Session::builder().map_err(|error| format!("onnx runtime: {error}"))?;
    builder = builder
        .with_execution_providers([ort::ep::CPU::default().with_arena_allocator(false).build()])
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder = builder
        .with_intra_threads(threads.clamp(1, 8))
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder = builder
        .with_memory_pattern(false)
        .map_err(|error| format!("onnx runtime: {error}"))?;
    builder
        .commit_from_file(path)
        .map_err(|error| format!("{}: {error}", file_name(path)))
}

fn file_name(path: &Path) -> String {
    path.file_name().map(|name| name.to_string_lossy().into_owned()).unwrap_or_default()
}

/// The element type of the session's input `name`.
pub(crate) fn input_type(session: &Session, name: &str) -> Result<TensorElementType, String> {
    let outlet = session
        .inputs()
        .iter()
        .find(|input| input.name() == name)
        .ok_or_else(|| format!("the model has no input {name:?}"))?;
    match outlet.dtype() {
        ValueType::Tensor { ty, .. } => Ok(*ty),
        other => Err(format!("input {name:?} is not a tensor: {other:?}")),
    }
}

/// The name of the model's first output (exports name it differently).
pub(crate) fn first_output(session: &Session) -> Result<String, String> {
    session.outputs().first().map(|o| o.name().to_owned()).ok_or_else(|| "the model has no output".to_owned())
}

/// The name of the model's first input.
pub(crate) fn first_input(session: &Session) -> Result<String, String> {
    session.inputs().first().map(|i| i.name().to_owned()).ok_or_else(|| "the model has no input".to_owned())
}

/// [`run`] with input names known only at run time.
pub(crate) fn run_named(
    session: &mut Session,
    inputs: Vec<(String, DynValue)>,
    output: &str,
) -> Result<(Vec<usize>, Vec<f32>), String> {
    let inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> =
        inputs.into_iter().map(|(name, value)| (name.into(), value.into())).collect();
    let outputs = session.run(inputs).map_err(|error| format!("model: {error}"))?;
    let value = outputs
        .get(output)
        .ok_or_else(|| format!("the model has no output {output:?}"))?;
    read_floats(value)
}

/// `data` as a tensor of `shape` in the float type `ty` (f32 or f16).
pub(crate) fn floats(ty: TensorElementType, shape: &[usize], data: &[f32]) -> Result<DynValue, String> {
    let shape = shape.to_vec();
    match ty {
        TensorElementType::Float32 => Tensor::from_array((shape, data.to_vec()))
            .map(|tensor| tensor.into_dyn())
            .map_err(|error| format!("tensor: {error}")),
        TensorElementType::Float16 => {
            let halves: Vec<half::f16> = data.iter().map(|value| half::f16::from_f32(*value)).collect();
            Tensor::from_array((shape, halves))
                .map(|tensor| tensor.into_dyn())
                .map_err(|error| format!("tensor: {error}"))
        }
        other => Err(format!("a float tensor was wanted as {other:?}")),
    }
}

/// `data` as a tensor of `shape` in the integer or float type `ty`: token
/// ids and timesteps are asked for as i32, i64 or a float, export by export.
pub(crate) fn numbers(ty: TensorElementType, shape: &[usize], data: &[i64]) -> Result<DynValue, String> {
    let shape = shape.to_vec();
    match ty {
        TensorElementType::Int64 => Tensor::from_array((shape, data.to_vec()))
            .map(|tensor| tensor.into_dyn())
            .map_err(|error| format!("tensor: {error}")),
        TensorElementType::Int32 => Tensor::from_array((shape, data.iter().map(|value| *value as i32).collect::<Vec<i32>>()))
            .map(|tensor| tensor.into_dyn())
            .map_err(|error| format!("tensor: {error}")),
        TensorElementType::Float32 | TensorElementType::Float16 => {
            let as_floats: Vec<f32> = data.iter().map(|value| *value as f32).collect();
            floats(ty, &shape, &as_floats)
        }
        other => Err(format!("a number tensor was wanted as {other:?}")),
    }
}

/// A float output read as `f32`, with its shape.
pub(crate) fn read_floats(value: &DynValue) -> Result<(Vec<usize>, Vec<f32>), String> {
    if let Ok((shape, data)) = value.try_extract_tensor::<f32>() {
        return Ok((shape.iter().map(|dim| *dim as usize).collect(), data.to_vec()));
    }
    let (shape, data) = value
        .try_extract_tensor::<half::f16>()
        .map_err(|error| format!("output: {error}"))?;
    Ok((
        shape.iter().map(|dim| *dim as usize).collect(),
        data.iter().map(|value| value.to_f32()).collect(),
    ))
}

/// Runs `session` on named inputs and reads its output `output` as `f32`.
pub(crate) fn run(
    session: &mut Session,
    inputs: Vec<(&'static str, DynValue)>,
    output: &str,
) -> Result<(Vec<usize>, Vec<f32>), String> {
    let inputs: Vec<(std::borrow::Cow<'static, str>, SessionInputValue<'_>)> =
        inputs.into_iter().map(|(name, value)| (name.into(), value.into())).collect();
    let outputs = session.run(inputs).map_err(|error| format!("model: {error}"))?;
    let value = outputs
        .get(output)
        .ok_or_else(|| format!("the model has no output {output:?}"))?;
    read_floats(value)
}
