import { TreeNode } from '@openng/optimus-ui/api';
import { GNetMessage } from './gnet.message';

/** Builds reply branches independently of message order; orphaned replies remain root messages. */
export function buildGNetMessageTree(messages: readonly GNetMessage[]): {
  roots: TreeNode<GNetMessage>[];
  nodeMap: Map<number, TreeNode<GNetMessage>>;
} {
  const nodeMap = new Map<number, TreeNode<GNetMessage>>();
  for (const message of messages) {
    if (message.idGNetMessage != null) nodeMap.set(message.idGNetMessage, { data: message, leaf: true });
  }
  const roots: TreeNode<GNetMessage>[] = [];
  for (const message of messages) {
    if (message.idGNetMessage == null) continue;
    const node = nodeMap.get(message.idGNetMessage);
    if (!node) continue;
    const parent = message.replyTo == null ? undefined : nodeMap.get(message.replyTo);
    if (parent && parent !== node) {
      parent.leaf = false;
      (parent.children ??= []).push(node);
    } else {
      roots.push(node);
    }
  }
  return { roots, nodeMap };
}
