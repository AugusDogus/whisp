// Hand-written companion to the generated WhispCore.swift (do not delete when
// regenerating). `description` comes from the Rust `Display` implementation,
// which is user-presentable and never contains secrets.
import Foundation

extension CoreError: CustomStringConvertible, LocalizedError {
  public var errorDescription: String? { description }
}
