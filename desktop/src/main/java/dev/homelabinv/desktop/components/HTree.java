package dev.homelabinv.desktop.components;

import java.awt.event.MouseEvent;
import javax.swing.JTree;
import javax.swing.tree.TreeModel;
import javax.swing.tree.TreeNode;

/** The app's tree: Mac mouse rules (SPEC-MENUS 5.6). Use it instead of {@link JTree}. */
public class HTree extends JTree {
  private static final long serialVersionUID = 1L;

  public HTree() {
    super();
  }

  public HTree(TreeModel model) {
    super(model);
  }

  public HTree(TreeNode root) {
    super(root);
  }

  @Override
  protected void processMouseEvent(MouseEvent e) {
    if (!MacMouse.isMacCtrlClick(e)) {
      super.processMouseEvent(e);
      return;
    }
    int row = getRowForLocation(e.getX(), e.getY());
    int[] before = getSelectionRows();
    MacMouse.handle(
        row,
        before == null ? new int[0] : before,
        () -> super.processMouseEvent(e),
        this::setSelectionRows);
  }
}
