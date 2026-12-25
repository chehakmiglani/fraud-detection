variable "subscription_id" {
  type = string
}
variable "alert_email" {
  type        = string
  description = "Gets the budget warnings"
}
variable "repo_url" {
  type        = string
  description = "Public GitHub address of this repository, ending in .git"
  validation {
    condition     = can(regex("^https://github\\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$", var.repo_url))
    error_message = "Must look like https://github.com/you/fraud-detection.git"
  }
}
variable "name" {
  type        = string
  description = "Becomes the web address, so it must be unique in the region"
  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{3,40}[a-z0-9]$", var.name))
    error_message = "Use lowercase letters, digits and dashes."
  }
}
variable "location" {
  type    = string
  default = "centralindia"
}
variable "vm_size" {
  type        = string
  default     = "Standard_B2ms"
  description = "Needs 8 GB of memory"
}
variable "git_ref" {
  type    = string
  default = "main"
  validation {
    condition     = can(regex("^[A-Za-z0-9._/-]+$", var.git_ref))
    error_message = "Must be a branch, tag or commit."
  }
}
variable "ssh_public_key_file" {
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
  description = "Azure requires a key even though the SSH port stays closed"
}
variable "monthly_budget" {
  type        = number
  default     = 50
  description = "In your subscription's own currency"
}
