//! `#[whisp_core_macros::export]`: `#[uniffi::export(async_runtime = "tokio")]`
//! with every `async fn` body run through `crate::wake::detached`.
//!
//! UniFFI 0.31 invokes the foreign continuation while holding the future's
//! scheduler lock, and Kotlin resumes a `Dispatchers.Main.immediate` coroutine
//! inline when the wake arrives on the main thread, so a core future woken on
//! the main thread (by another core future's poll or drop there, in our code
//! or in a dependency such as hyper's connection pool) is polled reentrantly
//! and the app hangs. Wrapping each exported body means no foreign waker is
//! ever woken by core code directly: every wake is forwarded from a runtime
//! task (see `wake.rs`). Signatures, doc comments and the exported API are
//! unchanged, and dropping the exported future still drops the body in place.
use proc_macro::TokenStream;
use quote::quote;
use syn::{ImplItem, ItemImpl, parse_macro_input};

#[proc_macro_attribute]
pub fn export(args: TokenStream, item: TokenStream) -> TokenStream {
    if !args.is_empty() {
        return syn::Error::new(
            proc_macro2::Span::call_site(),
            "`whisp_core_macros::export` takes no arguments",
        )
        .to_compile_error()
        .into();
    }
    let mut item = parse_macro_input!(item as ItemImpl);
    for member in &mut item.items {
        let ImplItem::Fn(method) = member else {
            continue;
        };
        if method.sig.asyncness.is_none() {
            continue;
        }
        let body = &method.block;
        method.block = syn::parse_quote!({
            crate::wake::detached(async move #body).await
        });
    }
    quote!(
        #[::uniffi::export(async_runtime = "tokio")]
        #item
    )
    .into()
}
