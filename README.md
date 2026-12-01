<p align="center">
  <img src="docs/awt-full-wordmark.png" alt="Advanced Web Tools Framework" width="320">
</p>

# AWT Helper

**Create, build, and deploy AWT packages from PhpStorm.**

AWT Helper brings your AWT development workflow into the IDE you already use. Set up a new package, add your branding, manage dependencies, and deliver changes without switching between tools for every step.

Built for developers creating plugins, themes, and system packages for Advanced Web Tools.

## From idea to package

Start with a guided project setup that brings the essentials together. Enter your package details, choose an AWT installation or download the framework, and get a project ready for development.

Choose icon and preview images directly from your computer. AWT Helper copies them into your package and updates the package details automatically.

Use your configured PhpStorm interpreter, or select a local PHP executable during setup.

## Import an existing AWT package

In **New Project → AWT Package**, choose **Import local project** to copy an existing directory to a new location, or **Import from Git** to clone a repository. For private repositories, including those owned by an organization, paste the HTTPS or SSH clone URL and authenticate through PhpStorm or your Git credential setup.

The import looks for one package with `manifest.json` and `main.php` at the root or in a direct subdirectory. It installs the latest published AWT build environment. Flat packages are moved into a folder named after the manifest, so this layout change will appear in the working tree when importing from Git.

Choose **Build only** to get started without a framework. You can configure one later under **Settings → AWT Helper**.

## Keep your dependencies within reach

Choose **Find Dependency** in the package wizard to search the AWT Marketplace, filter by AWT version, and select a release. The wizard fills in the package name, exact release version, and download URL. You can also add dependencies manually using direct ZIP download links.

AWT Helper downloads the packages and makes their code available for completion and navigation in PhpStorm. If a dependency download fails during project creation, the project still opens and the dependency stays in the manifest.

Refresh them whenever you need to with **AWT: Reload Dependencies**, available from the Tools menu and the project context menu.

| Platform | Reload dependencies |
| --- | --- |
| Windows / Linux | **Ctrl+Alt+Shift+R** |
| macOS | **Cmd+Option+Shift+R** |

Choose **AWT: Update Dependencies** in the same menus to compare a declared version with Marketplace releases. The picker defaults to the configured framework version when available, or the package's minimum AWT version. Apply a release to update its manifest version and download URL, then refresh the corresponding PHP library.

## Build and deploy with confidence

Run **AWT: Validate Package** from the Tools menu or the project context menu to check the manifest, required files, package images, AWT compatibility, and PHP extensions. Select a finding and choose **Open Location** to jump to its file or settings.

Choose **AWT Build** to prepare a release package, or **AWT Build & Deploy** to build and send it to your running AWT development environment.

Control release names, enable fast builds, and choose whether to install or update your package. After a successful install deployment, AWT Helper automatically switches subsequent deployments to **update**.

Colored console output makes progress and results easier to follow. Project defaults keep your workflow consistent, while individual run configurations let you customize each deployment.

## Navigate between routes and controllers

Use **Go to Declaration** on the action string in an AWT `new Router(...)` call to open the controller method. Use **Find Usages** on the method to find the routes that call it. The template's literal `getController(...)` names also link to controller classes in the same package. Navigation supports statically identifiable controllers, including direct construction and simple local assignments.

## Preview your work locally

Run your AWT development server directly from PhpStorm. AWT Helper can open your browser when the server is ready, so you can move from editing to previewing with fewer steps.

Work with an existing AWT installation, set up a downloaded framework for local development, or use the framework as a code reference.

New framework installations use SQLite. Enter a website name and an optional URL path. The installer creates `awt_db.sqlite` in the framework directory and requires PHP 8.3 or newer with PDO SQLite.

## Get started

1. Download the AWT Helper plugin ZIP from the repository’s **Releases** page. Install it through **Settings → Plugins → Install Plugin from Disk**, then restart PhpStorm.
2. Choose **New Project → AWT Package** and follow the setup steps.
3. Add your package details, images, and dependencies, then choose your framework.
4. Develop your package and use **AWT Build** or **AWT Build & Deploy** when you’re ready.

Manage your preferences at any time under **Settings → AWT Helper**.
